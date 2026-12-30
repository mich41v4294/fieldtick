package app.fieldtick.ui.map

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.fieldtick.map.MapPalette
import app.fieldtick.audio.speech.GuidanceSpeech
import app.fieldtick.audio.speech.GuideTurn
import app.fieldtick.model.coroutines.runCatchingCancellable
import app.fieldtick.model.coverage.NavAudioGuide
import app.fieldtick.model.coverage.NavSpeech
import app.fieldtick.model.coverage.NavTurn
import app.fieldtick.data.CoverageBox
import app.fieldtick.data.CoverageRepository
import app.fieldtick.data.coverage.CoverageMember
import app.fieldtick.data.coverage.GroupCoverage
import app.fieldtick.data.coverage.GroupSweepPlan
import app.fieldtick.group.MemberId
import app.fieldtick.group.SweepSplit
import app.fieldtick.data.db.AreaKind
import app.fieldtick.data.db.SurveyArea
import app.fieldtick.data.coverage.AcceptResult
import app.fieldtick.data.coverage.LineAction
import app.fieldtick.data.coverage.LineClaims
import app.fieldtick.data.coverage.PlanParams
import app.fieldtick.data.coverage.ProposalEffect
import app.fieldtick.data.coverage.RunningSweep
import app.fieldtick.data.coverage.SweepProposalTracker
import app.fieldtick.map.GeoBounds
import app.fieldtick.model.GeoFix
import app.fieldtick.model.coverage.AreaEditor
import app.fieldtick.model.coverage.BoundaryFailure
import app.fieldtick.model.coverage.BoundaryOutcome
import app.fieldtick.model.coverage.BoundaryRecorder
import app.fieldtick.model.coverage.BoundaryWalk
import app.fieldtick.model.coverage.CircleArea
import app.fieldtick.model.terrain.ElevationSamplesCodec
import app.fieldtick.model.terrain.TerrainSweepPlanner
import app.fieldtick.model.coverage.SweepMode
import app.fieldtick.model.coverage.WalkFix
import app.fieldtick.map.CoverageCellSet
import app.fieldtick.map.CoverageGeoJson
import app.fieldtick.map.GeoJsonBuilder
import app.fieldtick.map.LatLon
import app.fieldtick.map.MapPosition
import app.fieldtick.map.MapViewport
import app.fieldtick.map.SweepLineState
import app.fieldtick.map.Navigation
import app.fieldtick.map.ui.CoverageSweepPlugin
import app.fieldtick.model.coverage.AreaCoverageResult
import app.fieldtick.model.coverage.CoverageGrid
import app.fieldtick.model.coverage.CoverageLookup
import app.fieldtick.model.coverage.CoverageParams
import app.fieldtick.model.coverage.Geo
import app.fieldtick.model.coverage.GeoPoint
import app.fieldtick.model.coverage.GeoPolygon
import app.fieldtick.model.coverage.PolygonCodec
import app.fieldtick.model.coverage.SetCoverage
import app.fieldtick.model.coverage.SweepCue
import app.fieldtick.model.coverage.SweepCueTracker
import app.fieldtick.model.coverage.SweepPlan
import app.fieldtick.model.coverage.SweepProgress
import app.fieldtick.model.coverage.UnionCoverage
import app.fieldtick.prefs.UiPrefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** What the user is doing in the coverage tools. */
internal sealed interface CoverageMode {
    data object Idle : CoverageMode

    /**
     * The polygon editor: drawing a new area ([areaId] null) or changing a saved one. Every way of making an area ends here
     * (a walked boundary opens it for a last touch-up).
     * @property selected the corner touched last, the one "Move it here" acts on
     */
    data class Editing(
        val editor: AreaEditor,
        val areaId: Long? = null,
        val kind: AreaKind = AreaKind.DRAWN,
        /** Altitudes recorded while walking the boundary (kept with the area). */
        val elevation: String? = null,
        val selected: Int? = null,
        val notice: EditorNotice? = null,
        val label: String = "",
    ) : CoverageMode

    /** Walking the boundary: [recording] from Start to Stop. */
    data class Walking(
        val recording: Boolean = false,
        val points: Int = 0,
        val walkedM: Double = 0.0,
        val accuracyM: Float? = null,
        val failed: BoundaryFailure? = null,
        val noPosition: Boolean = false,
    ) : CoverageMode

    /** A circle around [center] ([areaId] set when editing a saved circle). */
    data class CircleTool(val areaId: Long? = null, val center: GeoPoint? = null, val radiusM: Double = 30.0) : CoverageMode

    /** "Pick an area from an imported layer": tap a polygon; [candidate] is the one under the last tap. */
    data class Picking(val candidate: ImportedArea? = null, val missed: Boolean = false) : CoverageMode

    /** A saved area's panel (percent covered, plan a sweep, edit, delete). */
    data class AreaPanel(val id: Long) : CoverageMode

    /** The plan preview of area [areaId] (state in [CoverageUi.plan]). */
    data class Planning(val areaId: Long) : CoverageMode
}

internal enum class EditorNotice { WALK_OPEN_END }

/** The plan preview sheet. */
internal data class PlanUi(
    val areaId: Long,
    val areaName: String,
    val areaM2: Double,
    val options: PlanOptions,
    val computation: PlanComputation? = null,
    val terrain: TerrainLoad = TerrainLoad(null, null),
    val computing: Boolean = true,
    val fetching: Boolean = false,
    /** The source "Get elevation" is asking right now (terrain label, `terrarium` = coarse tiles), null before the first answer. */
    val fetchProgress: String? = null,
    /** Why the last "Get elevation" did not bring the data (a fallback from the walks may be loaded anyway). */
    val fetchFailure: ElevationFailure? = null,
    /** Automatic was chosen for steep ground because elevation arrived: the one-line reason is shown. */
    val steepNote: Boolean = false,
    /** Share of the area already covered by earlier surveys (null while measuring). */
    val coveredPercent: Double? = null,
)

/** A declined proposal in the list. */
internal data class DeclinedUi(
    val planId: String,
    val proposerName: String,
    val areaName: String,
    val lines: Int,
    val declinedAtMs: Long,
    /** A newer plan took its place: listed, but it cannot be accepted. */
    val replaced: Boolean,
)

/** A sweep another member proposed, as the prompt shows it. */
internal data class ProposalUi(
    val planId: String,
    val proposerName: String,
    val areaName: String,
    val lines: Int,
    val minutes: Int,
    val previewing: Boolean = false,
    /** Name of the sweep that would be replaced, while the confirmation is open. */
    val replacing: String? = null,
    /** Who has accepted this plan so far (the proposer included): the lines are split among them. */
    val accepted: List<String> = emptyList(),
)

/** The sweep line a tap selected: who walks it and what the tap can do. */
internal data class LineUi(
    val index: Int,
    val total: Int,
    val lengthM: Double,
    val ownerName: String?,
    val ownerIsMe: Boolean,
    val action: LineAction,
    val done: Boolean,
)

/** A saved area as the UI lists it. */
internal data class AreaRow(
    val id: Long,
    val name: String,
    val sourceLabel: String,
    val areaM2: Double,
    val sweeping: Boolean,
    /** Percent covered by my surveys (and the group's) once measured, else null. */
    val percent: Double? = null,
    val kind: AreaKind = AreaKind.DRAWN,
    val lastSweptMs: Long? = null,
    /** Bounding box of the outline: a map search result for this area fits the map to it (like [MapFocus.Area]). */
    val bounds: app.fieldtick.map.GeoBounds? = null,
)

/** The running sweep as the bottom card shows it. */
internal data class SweepStatus(
    val areaId: Long,
    val areaName: String,
    val totalLines: Int,
    val myLines: Int,
    val doneMine: Int,
    /** 1-based ordinal of my next line among my lines; null when all of mine are done. */
    val nextOrdinal: Int?,
    val overallPercent: Int,
    val lengthLeftM: Double,
    val bearingDeg: Double,
    val spacingM: Double,
    val members: Int,
    val finished: Boolean,
    /** Distance to the start of my next line and which way to it; null without a position. */
    val toNextM: Double? = null,
    /** Group sweep: who proposed it ("me" = [proposedByMe]); null for a sweep of my own. */
    val proposerName: String? = null,
    val proposedByMe: Boolean = false,
    /** My current speed against the coverage rules: a hint shows when the ground I cross is not (fully) counted. */
    val pace: app.fieldtick.model.coverage.Pace = app.fieldtick.model.coverage.Pace.NORMAL,
    /** When this sweep was started (epoch ms), null when unknown. */
    val startedWallMs: Long? = null,
)

/**
 * What a sweep achieved, for the "End sweep?" dialog (still running: [ended] false) and the summary after it (true).
 * [canContinue]: the stopped plan is still known here, so "Continue" can start it again with the earlier coverage counted.
 */
internal data class SweepSummary(
    val areaId: Long,
    val areaName: String,
    val percent: Int,
    val linesDone: Int,
    val linesTotal: Int,
    val durationMs: Long?,
    val finds: Int,
    val peakMicroSvH: Double?,
    val ended: Boolean = false,
    val canContinue: Boolean = false,
)

internal data class CoverageUi(
    val enabled: Boolean = false,
    val allSurveys: Boolean = true,
    val footprintM: Float = 3f,
    val spacingM: Float = 4f,
    val audioCues: Boolean = false,
    val mode: CoverageMode = CoverageMode.Idle,
    val areas: List<AreaRow> = emptyList(),
    val sweep: SweepStatus? = null,
    /** Coverage of the open area's panel. */
    val panelCoverage: AreaCoverageResult? = null,
    /** The layer is on but the map is zoomed out too far to draw 3 m cells. */
    val zoomIn: Boolean = false,
    /** More covered cells than can be drawn in this view. */
    val tooMany: Boolean = false,
    /** Sweep lines could not be generated (area too large for the spacing, bad area). */
    val sweepFailed: Boolean = false,
    /** The failure is that the lines do not fit the shared plan (the card says to use wider spacing or another style). */
    val sweepTooBig: Boolean = false,
    val groupMembers: Int = 0,
    /** Navigate to: speak distance and direction. */
    val navVoice: Boolean = false,
    /** A group outing is running: the plan is shared, so spacing and direction are whole numbers. */
    val inOuting: Boolean = false,
    val plan: PlanUi? = null,
    /** The saved-areas list (the sweep flow's home) is open. */
    val areasOpen: Boolean = false,
    val proposal: ProposalUi? = null,
    val line: LineUi? = null,
    /** Proposals the user declined ("Not now"), newest first; can be accepted from the list unless replaced. */
    val declined: List<DeclinedUi> = emptyList(),
    /** The "Declined proposals" list is expanded. */
    val declinedOpen: Boolean = false,
    /** Right after "Not now": the plan the "Undo" bar brings back. */
    val undoPlanId: String? = null,
    /** The declined plan whose lines are shown on the map. */
    val declinedPreview: String? = null,
    /** The "End sweep?" confirmation (ended = false) or the summary of the sweep just ended (ended = true). */
    val endSweep: SweepSummary? = null,
)

/**
 * The way back to a proposal answered "Not now" (GROUP_MODE.md 15.3). It used to show only beside a running sweep or the open
 * saved-areas list, so a member with no area of their own never found it: now it shows on the idle map whenever a declined
 * proposal can still be accepted (or the list is open), and the Group screen links to it.
 */
/** The camera for the declined-proposals list: every listed area in view, padded so the cards do not hide them. */
internal object DeclinedFraming {
    fun bounds(boxes: List<GeoBounds>): GeoBounds? {
        val all = boxes.filter { it.isValid }.reduceOrNull { a, b -> a.union(b) } ?: return null
        val dLat = (all.north - all.south) * 0.15 + 1e-5
        val dLon = (all.east - all.west) * 0.15 + 1e-5
        return GeoBounds((all.south - dLat).coerceAtLeast(-90.0), (all.west - dLon).coerceAtLeast(-180.0), (all.north + dLat).coerceAtMost(90.0), (all.east + dLon).coerceAtMost(180.0))
    }
}

internal object DeclinedProposalsEntry {
    /** Declined proposals that can still be accepted (not replaced by a newer plan of the outing). */
    fun acceptable(ui: CoverageUi): Int = ui.declined.count { !it.replaced }

    /** The "Declined proposals (n)" pill on the map: idle, no proposal asking right now, something to accept or the list open. */
    fun showOnMap(ui: CoverageUi): Boolean =
        ui.mode == CoverageMode.Idle && ui.proposal == null && ui.declined.isNotEmpty() && (acceptable(ui) > 0 || ui.declinedOpen)
}

/** Colours the map draws with (taken from the theme by the composable). */
internal class CoverageColors(val me: Int, val done: Int, val area: Int, val others: List<Int>)

/**
 * The coverage layer, the area tools and the sweep helper of the Map tab. Owns no UI: the composables read [ui] and call
 * the functions; the map is updated through [plugin].
 *
 * Data flow: every few seconds (and on every camera move) it asks the repository to mark the newest samples, reads the
 * covered cells of the viewport, adds the cells other group members reported and pushes the GeoJSON to the plugin. While a
 * sweep runs it also recomputes which lines are covered (from the union of my surveys since the sweep started and the
 * members' cells), picks my next line, and speaks the cues when they are switched on.
 */
internal class CoverageSweepController(
    private val scope: CoroutineScope,
    private val repo: suspend () -> CoverageRepository,
    private val prefs: kotlinx.coroutines.flow.Flow<UiPrefs>,
    private val updatePrefs: suspend ((UiPrefs) -> UiPrefs) -> Unit,
    private val activeSessionId: () -> Long?,
    private val group: kotlinx.coroutines.flow.StateFlow<GroupCoverage?>,
    private val speak: (GuidanceSpeech) -> Unit,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val tickMs: Long = 3_000,
    /** The phone's own position from the running survey (the screen may be off or on another tab). */
    private val ownPosition: () -> MapPosition? = { null },
    /** The target of "Navigate to" right now (with a moving target's latest position), null when none. */
    private val navTarget: () -> MapFocus.Target? = { null },
    /** The phone's latest GPS fix with altitude (the boundary walk keeps the altitudes), null without one. */
    private val ownFix: () -> GeoFix? = { null },
    /** Shows a rectangle on the map (Show on map). */
    private val flyTo: (GeoBounds) -> Unit = {},
    /** Elevation data for the plan preview. */
    private val terrain: TerrainSource = WalksTerrainSource,
    /** Declined and stopped shared plans, kept across restarts. */
    private val proposalMemory: app.fieldtick.data.coverage.ProposalMemory = app.fieldtick.data.coverage.ProposalMemory.None,
    /** Lanes walked through, kept with the running sweep across restarts. */
    private val passedStore: PassedLanesStore = PassedLanesStore.None,
) {
    val plugin = CoverageSweepPlugin()

    var ui by mutableStateOf(CoverageUi())
        private set

    /** Name of an area made from the outing's shared plan (localized by the screen). */
    var groupAreaName: String = "Group area"

    var colors: CoverageColors = CoverageColors(MapPalette.COVERAGE, 0xFF9E9E9E.toInt(), MapPalette.COVERAGE, listOf(0xFFE65100.toInt(), 0xFF6A1B9A.toInt(), 0xFF2E7D32.toInt(), 0xFFAD1457.toInt()))

    private var viewport: MapViewport? = null
    private var position: MapPosition? = null
    private val kick = Channel<Unit>(Channel.CONFLATED)

    private val simplifiedNotes = Channel<app.fieldtick.data.AreaSimplification>(Channel.BUFFERED)

    /** One event per saved area whose outline was thinned to fit the size limit ("Area simplified from N to M points"); the map shows it in its snackbar. */
    val simplified: kotlinx.coroutines.flow.Flow<app.fieldtick.data.AreaSimplification> = simplifiedNotes.receiveAsFlow()
    private var areas: List<SurveyArea> = emptyList()

    /** Cells reported by other members (grid = the local grid only), per member. */
    private val remote = HashMap<MemberId, HashSet<Long>>()
    private var members: List<CoverageMember> = emptyList()

    private val proposals = SweepProposalTracker(proposalMemory)
    private var recorder = BoundaryRecorder()
    private var planJob: Job? = null
    private var lastAssignment: Map<MemberId, List<Int>> = emptyMap()
    private var publishedGroup: GroupCoverage? = null
    private var publishedSession: Long? = null
    private var tracker: SweepCueTracker? = null
    private var trackerKey: Any? = null
    private var lastFractions: DoubleArray = DoubleArray(0)

    /** Lanes of the running sweep whose far end I reached (done even when the coverage stayed under the threshold). */
    private var passed: Set<Int> = emptySet()
    private var passedFor: Long? = null
    private var endedPlan: SweepPlan? = null

    /** The outing's plan of the group sweep that was just ended, while the outing still runs it: "Continue" re-joins it. */
    private var endedGroupPlan: GroupSweepPlan? = null
    private var passedStartedAt: Long = 0L
    private var pace = app.fieldtick.model.coverage.PaceTracker()
    private var lastView: SweepView? = null
    private var lastPlan: SweepPlan? = null
    private var jobs: List<Job> = emptyList()

    /** Starts the background work; call once (a [kotlinx.coroutines.LaunchedEffect] / remember scope). */
    fun start() {
        if (jobs.isNotEmpty()) return
        jobs = listOf(
            scope.launch {
                prefs.collect { p ->
                    ui = ui.copy(
                        enabled = p.coverageEnabled,
                        allSurveys = p.coverageScope != "SESSION",
                        footprintM = p.coverageFootprintM,
                        spacingM = p.sweepSpacingM,
                        audioCues = p.sweepAudioCues,
                        navVoice = p.navVoiceGuidance,
                    )
                    plugin.coverageVisible = p.coverageEnabled
                    kick.trySend(Unit)
                }
            },
            // A group was deleted or left: its declined proposals go from the list (and the disk).
            scope.launch { proposalMemory.wiped.collect { proposals.forgetDeclinedDetails(); refreshDeclined() } },
            scope.launch { repo().simplifications.collect { simplifiedNotes.trySend(it) } },
            scope.launch {
                repo().observeAreas().collect { list ->
                    areas = list
                    ui = ui.copy(areas = list.map { it.toRow() })
                    kick.trySend(Unit)
                }
            },
            scope.launch {
                group.collectLatest { g ->
                    remote.clear()
                    members = emptyList()
                    if (g == null) {
                        proposals.reset()
                        ui = ui.copy(groupMembers = 0, inOuting = false, proposal = null, line = null, declined = emptyList(), declinedOpen = false, undoPlanId = null, declinedPreview = null)
                        plugin.selectedLine = null
                        kick.trySend(Unit)
                        return@collectLatest
                    }
                    ui = ui.copy(inOuting = true)
                    val membersJob = launch { g.members.collect { members = it; ui = ui.copy(groupMembers = it.size); refreshProposal(); kick.trySend(Unit) } }
                    // The outing's latest plan: my own proposal runs at once, somebody else's is offered to me (Accept / Not now).
                    val planJob = launch { g.plan.collect { onGroupPlan(it) } }
                    val claimsJob = launch { g.claims.collect { kick.trySend(Unit) } }
                    val cellsJob = launch {
                        g.source.remoteCells().collect { rc ->
                            if (rc.gridId == CoverageGrid.GRID_ID) {
                                remember(rc.memberId, rc.cells)
                                kick.trySend(Unit)
                            }
                        }
                    }
                    // Cells that arrived while this screen was not collecting (app restart, a reconnect sync): read them from the store.
                    val seedJob = launch {
                        runCatchingCancellable { g.union(CoverageGrid.GRID_ID) }.getOrNull()?.let { u ->
                            // Wait (briefly) for the roster: without it "me" is unknown and my own cells would be filed as a friend's.
                            val me = (members.firstOrNull { it.isMe } ?: kotlinx.coroutines.withTimeoutOrNull(5_000) { g.members.first { m -> m.any { it.isMe } }.first { it.isMe } })?.id
                            for ((member, cells) in u.entries.groupBy({ it.value }, { it.key })) {
                                if (member != me) remember(member, cells.toLongArray())
                            }
                            kick.trySend(Unit)
                        }
                    }
                    membersJob.join(); cellsJob.join(); planJob.join(); seedJob.join(); claimsJob.join()
                }
            },
            scope.launch {
                // Spoken navigation: once a second while there is a target; silent (and idle) otherwise.
                while (true) {
                    delay(NAV_TICK_MS)
                    navTick()
                    walkTick()
                }
            },
            scope.launch {
                kick.receiveAsFlow().collectLatest {
                    refresh()
                    // Coalesces bursts, then follows the recorder's flushes while something needs the cells.
                    while (needsLoop()) {
                        delay(tickMs)
                        refresh()
                    }
                }
            },
        )
    }

    fun stop() {
        jobs.forEach { it.cancel() }
        jobs = emptyList()
    }

    /** Remembers other members' cells in memory (for the sweep) and in the store (so the layer and the percent keep them). */
    private suspend fun remember(member: MemberId, cells: LongArray) {
        val set = remote.getOrPut(member) { HashSet() }
        // A grow-only set per member, bounded: a misbehaving peer cannot grow it without limit.
        if (set.size < MAX_REMOTE_CELLS) cells.forEach { c -> set += c }
        runCatchingCancellable { repo().addRemoteCells(member.hex, cells) }
    }

    /** In an outing my cells must reach the group even with the layer off and no sweep running. */
    private fun needsLoop(): Boolean = ui.enabled || areas.any { it.sweepActive } || group.value != null

    // ---- inputs from the map

    fun onViewport(v: MapViewport) {
        viewport = v
        if (ui.enabled) kick.trySend(Unit)
    }

    /** Own position (1 Hz while surveying or tracking): drives the off-line cue and the distance to the next line. */
    fun onPosition(p: MapPosition?) {
        position = p
        if (p != null && !p.stale) pace.add(nowMs(), p.lat, p.lon)
        val t = tracker ?: return
        val plan = lastPlan ?: return
        if (p == null) return
        val here = GeoPoint(p.lat, p.lon)
        if (markPassed(plan, lastView?.next, here)) kick.trySend(Unit)
        val cues = t.update(nowMs(), here, lastFractions, passed)
        if (ui.audioCues) cues.forEach(::speakCue)
        val view = lastView
        val next = view?.next?.let { plan.lines.getOrNull(it) }
        val st = ui.sweep
        if (st != null && next != null) {
            ui = ui.copy(sweep = st.copy(toNextM = Geo.distanceM(p.lat, p.lon, next.start.lat, next.start.lon)))
        }
    }

    /**
     * Walking past the end of my next lane finishes it when most of it was covered: the lane counts as done even if the
     * footprint left holes (a fast pace, GNSS jitter). Returns true when a lane was newly marked.
     */
    private fun markPassed(plan: SweepPlan, next: Int?, at: GeoPoint): Boolean {
        val line = next?.let { plan.lines.getOrNull(it) } ?: return false
        if (next in passed) return false
        val tolerance = maxOf(plan.spacingM, 3.0)
        if (!SweepProgress.walkedPastEnd(line, lastFractions.getOrElse(next) { 0.0 }, at, tolerance)) return false
        passed = passed + next
        passedFor?.let { passedStore.save(it, passedStartedAt, passed) }
        return true
    }

    // ---- navigate to (voice)

    fun setNavVoice(on: Boolean) = scope.launch { updatePrefs { it.copy(navVoiceGuidance = on) } }

    private val navGuide = NavAudioGuide()
    private var navSessionTarget = false

    private fun navTick() {
        val t = navTarget()
        if (t == null || !ui.navVoice) {
            if (navSessionTarget) { navGuide.reset(); navSessionTarget = false }
            return
        }
        navSessionTarget = true
        val p = ownPosition()?.takeIf { !it.stale } ?: position?.takeIf { !it.stale } ?: return
        val g = Navigation.guidance(p, LatLon(t.lat, t.lon)) ?: return
        val say = navGuide.update(nowMs(), g.distanceM, g.relativeDeg, g.arrived) ?: return
        speak(guidanceOf(say))
    }

    private fun guidanceOf(say: NavSpeech): GuidanceSpeech = when (say) {
        NavSpeech.Arrived -> GuidanceSpeech.NavArrived
        is NavSpeech.Distance -> GuidanceSpeech.NavDistance(
            say.distanceM,
            when (say.turn) {
                NavTurn.STRAIGHT -> GuideTurn.STRAIGHT
                NavTurn.LEFT -> GuideTurn.LEFT
                NavTurn.RIGHT -> GuideTurn.RIGHT
                NavTurn.BEHIND -> GuideTurn.BEHIND
                null -> GuideTurn.UNKNOWN
            },
        )
    }

    // ---- layer settings

    fun setEnabled(on: Boolean) = scope.launch { updatePrefs { it.copy(coverageEnabled = on) } }
    fun setAllSurveys(all: Boolean) = scope.launch { updatePrefs { it.copy(coverageScope = if (all) "ALL" else "SESSION") } }
    fun setFootprint(m: Float) = scope.launch { updatePrefs { it.copy(coverageFootprintM = m.coerceIn(CoverageParams.MIN_FOOTPRINT_M.toFloat(), CoverageParams.MAX_FOOTPRINT_M.toFloat())) } }
    fun setSpacing(m: Float) = scope.launch { updatePrefs { it.copy(sweepSpacingM = m.coerceIn(1f, 20f)) } }
    fun setAudioCues(on: Boolean) = scope.launch { updatePrefs { it.copy(sweepAudioCues = on) } }

    // ---- areas: draw, walk, circle, pick, save, manage

    /** Taps on empty map add corners while the editor is open (the handles over the map consume their own taps). */
    private fun armMapTaps(onTap: (LatLon) -> Boolean) {
        plugin.drawing = true
        plugin.onDraftTap = onTap
    }

    fun startDrawing() {
        cancelTool(keepMode = true)
        armMapTaps { at -> editorAdd(at); true }
        setMode(CoverageMode.Editing(AreaEditor()))
    }

    /** Opens a saved area in the editor (a circle opens the circle tool, which keeps its centre and radius). */
    fun startEditing(id: Long) {
        val area = areas.firstOrNull { it.id == id } ?: return
        val polygon = PolygonCodec.decode(area.polygon) ?: return
        cancelTool(keepMode = true)
        showBounds(polygon)
        val circle = if (AreaKind.of(area.kind) == AreaKind.CIRCLE && area.circleLat != null && area.circleLon != null && area.circleRadiusM != null) area else null
        if (circle != null) {
            startCircleAt(id, GeoPoint(circle.circleLat!!, circle.circleLon!!), circle.circleRadiusM!!)
            return
        }
        armMapTaps { at -> editorAdd(at); true }
        setMode(CoverageMode.Editing(AreaEditor.of(polygon), areaId = id, kind = AreaKind.of(area.kind), elevation = area.elevationSamples, label = area.sourceLabel))
    }

    /** Finds the polygons of the visible imported layers under a tap (set by the map screen, which knows the layers). */
    var findImported: (LatLon) -> List<ImportedArea> = { emptyList() }

    fun startPicking(find: (LatLon) -> List<ImportedArea> = findImported) {
        cancelTool(keepMode = true)
        armMapTaps { at ->
            val hit = find(at).firstOrNull()
            setMode(CoverageMode.Picking(hit, missed = hit == null))
            true
        }
        setMode(CoverageMode.Picking())
    }

    fun cancelTool(keepMode: Boolean = false) {
        plugin.drawing = false
        plugin.onDraftTap = null
        plugin.setDraft(GeoJsonBuilder.EMPTY)
        recorder = BoundaryRecorder()
        if (!keepMode) setMode(CoverageMode.Idle)
    }

    // -- the polygon editor (state machine: AreaEditor)

    private fun editing(): CoverageMode.Editing? = ui.mode as? CoverageMode.Editing

    private fun edit(selected: Int? = null, keepSelected: Boolean = false, f: (AreaEditor) -> AreaEditor) {
        val m = editing() ?: return
        val next = f(m.editor)
        if (next == m.editor) return
        setMode(m.copy(editor = next, selected = if (keepSelected) m.selected?.takeIf { it < next.size } else selected?.takeIf { it < next.size }, notice = m.notice))
    }

    fun editorAdd(at: LatLon) {
        val m = editing() ?: return
        if (!at.isValid) return
        edit(selected = m.editor.size) { it.add(GeoPoint(at.lat, at.lon)) }
    }

    /** The glove- and TalkBack-friendly way: pan the map under the crosshair, press the button. */
    fun editorAddAtCentre() { plugin.centre()?.let(::editorAdd) ?: viewport?.center?.let(::editorAdd) }

    fun editorAddAtMe() { (ownPosition() ?: position)?.let { editorAdd(LatLon(it.lat, it.lon)) } }

    fun editorDelete(index: Int) = edit(selected = null) { it.delete(index) }

    /** A midpoint handle was tapped: a new corner in the middle of the edge. */
    fun editorInsert(edge: Int) = edit(selected = edge + 1) { it.insertOnEdge(edge) }

    fun editorUndo() = edit { it.undo() }

    fun editorRedo() = edit { it.redo() }

    /** Dragging a corner is one undo step: [editorBeginDrag] records it, [editorDrag] moves, no history per frame. */
    fun editorBeginDrag(index: Int) {
        val m = editing() ?: return
        if (index !in 0 until m.editor.size) return
        setMode(m.copy(editor = m.editor.checkpoint(), selected = index))
    }

    fun editorDrag(index: Int, at: LatLon) {
        val m = editing() ?: return
        if (!at.isValid) return
        setMode(m.copy(editor = m.editor.moveLive(index, GeoPoint(at.lat, at.lon)), selected = index))
    }

    /** A midpoint handle is dragged: insert the corner (one undo step) and carry on dragging it. Returns the new corner's index. */
    fun editorBeginInsertDrag(edge: Int): Int? {
        val m = editing() ?: return null
        if (m.editor.midpoint(edge) == null) return null
        setMode(m.copy(editor = m.editor.insertOnEdge(edge), selected = edge + 1))
        return edge + 1
    }

    fun editorMoveSelectedToCentre() {
        val m = editing() ?: return
        val i = m.selected ?: return
        val c = plugin.centre() ?: viewport?.center ?: return
        setMode(m.copy(editor = m.editor.move(i, GeoPoint(c.lat, c.lon))))
    }

    /** Saves the editor's polygon (a new area under [name], or the changed shape of the saved one). */
    fun saveEditing(name: String) {
        val m = editing() ?: return
        val polygon = m.editor.polygon?.takeIf { m.editor.canFinish } ?: return
        scope.launch {
            val r = repo()
            val id = if (m.areaId == null) {
                r.saveAreaOf(name, polygon, m.kind, m.label, elevationSamples = m.elevation)
            } else {
                r.updateAreaShape(m.areaId, polygon, if (m.kind == AreaKind.CIRCLE) AreaKind.DRAWN else m.kind).let { ok -> if (ok) m.areaId else null }
            }
            cancelTool()
            if (id != null) openArea(id)
        }
    }

    /** Position of corner [index] of the editor (for the handles). */
    fun corner(index: Int): LatLon? = editing()?.editor?.points?.getOrNull(index)?.let { LatLon(it.lat, it.lon) }

    /** Midpoint of edge [edge] of the editor. */
    fun midpoint(edge: Int): LatLon? = editing()?.editor?.midpoint(edge)?.let { LatLon(it.lat, it.lon) }

    /** Where the direction handle of the plan preview sits: the middle of the area. */
    fun planAnchor(): LatLon? {
        val id = ui.plan?.areaId ?: return null
        val polygon = areas.firstOrNull { it.id == id }?.let { PolygonCodec.decode(it.polygon) } ?: return null
        val ring = polygon.outer
        return LatLon(ring.sumOf { it.lat } / ring.size, ring.sumOf { it.lon } / ring.size)
    }

    // -- walk the boundary

    fun startWalking() {
        cancelTool(keepMode = true)
        setMode(CoverageMode.Walking())
    }

    fun beginWalk() {
        recorder = BoundaryRecorder()
        setMode(CoverageMode.Walking(recording = true, noPosition = currentFix() == null))
    }

    fun stopWalk() {
        val m = ui.mode as? CoverageMode.Walking ?: return
        if (!m.recording) return
        when (val o = recorder.finish()) {
            is BoundaryOutcome.Failed -> {
                setMode(CoverageMode.Walking(failed = o.reason, points = recorder.count, walkedM = recorder.walkedM))
                plugin.setDraft(GeoJsonBuilder.EMPTY)
            }
            is BoundaryOutcome.Ok -> {
                val r = o.result
                plugin.setDraft(GeoJsonBuilder.EMPTY)
                armMapTaps { at -> editorAdd(at); true }
                setMode(
                    CoverageMode.Editing(
                        AreaEditor.of(r.polygon), kind = AreaKind.WALKED,
                        elevation = ElevationSamplesCodec.encode(r.elevations).takeIf { r.elevations.isNotEmpty() },
                        notice = if (r.closingGapM > WALK_OPEN_END_M) EditorNotice.WALK_OPEN_END else null,
                    ),
                )
            }
        }
    }

    private fun currentFix(): WalkFix? {
        ownFix()?.takeIf { System.currentTimeMillis() - it.wallMs < 6_000 }?.let { return WalkFix(it.lat, it.lon, it.accuracyM, it.altitudeM, it.wallMs) }
        return position?.takeIf { !it.stale }?.let { WalkFix(it.lat, it.lon, it.accuracyM, null, nowMs()) }
    }

    /** One position a second while a boundary walk records. */
    internal fun walkTick() {
        val m = ui.mode as? CoverageMode.Walking ?: return
        if (!m.recording) return
        val fix = currentFix()
        if (fix == null) {
            if (!m.noPosition) setMode(m.copy(noPosition = true))
            return
        }
        recorder.add(fix)
        setMode(m.copy(points = recorder.count, walkedM = recorder.walkedM, accuracyM = fix.accuracyM, noPosition = false))
        if (recorder.count >= 2) plugin.setDraft(CoverageGeoJson.draft(recorder.fixes.map { LatLon(it.lat, it.lon) }, colors.area, closed = false))
    }

    // -- circle

    fun startCircle() {
        cancelTool(keepMode = true)
        val here = (ownPosition() ?: position)?.let { GeoPoint(it.lat, it.lon) } ?: (plugin.centre() ?: viewport?.center)?.let { GeoPoint(it.lat, it.lon) }
        startCircleAt(null, here, 30.0)
    }

    private fun startCircleAt(areaId: Long?, center: GeoPoint?, radiusM: Double) {
        armMapTaps { at -> setCircleCentre(GeoPoint(at.lat, at.lon)); true }
        setMode(CoverageMode.CircleTool(areaId, center, radiusM.coerceIn(CircleArea.MIN_RADIUS_M, CircleArea.MAX_RADIUS_M)))
    }

    private fun circle(): CoverageMode.CircleTool? = ui.mode as? CoverageMode.CircleTool

    fun setCircleCentre(p: GeoPoint) { val m = circle() ?: return; if (p.isValid) setMode(m.copy(center = p)) }
    fun setCircleCentreHere() { (ownPosition() ?: position)?.let { setCircleCentre(GeoPoint(it.lat, it.lon)) } }
    fun setCircleCentreMap() { (plugin.centre() ?: viewport?.center)?.let { setCircleCentre(GeoPoint(it.lat, it.lon)) } }
    fun setCircleCentreTarget() { navTarget()?.let { setCircleCentre(GeoPoint(it.lat, it.lon)) } }
    fun hasNavTarget(): Boolean = navTarget() != null
    fun hasPosition(): Boolean = (ownPosition() ?: position) != null

    fun setCircleRadius(r: Double) { val m = circle() ?: return; setMode(m.copy(radiusM = r.coerceIn(CircleArea.MIN_RADIUS_M, CircleArea.MAX_RADIUS_M))) }

    /** The circle as an editable polygon (for finer changes). */
    fun circleToCorners() {
        val m = circle() ?: return
        val polygon = m.center?.let { CircleArea.polygon(it, m.radiusM) } ?: return
        armMapTaps { at -> editorAdd(at); true }
        setMode(CoverageMode.Editing(AreaEditor.of(polygon), areaId = m.areaId, kind = AreaKind.DRAWN))
    }

    fun saveCircle(name: String) {
        val m = circle() ?: return
        val centre = m.center ?: return
        val polygon = CircleArea.polygon(centre, m.radiusM) ?: return
        scope.launch {
            val r = repo()
            val ring = Triple(centre.lat, centre.lon, m.radiusM)
            val id = if (m.areaId == null) r.saveAreaOf(name, polygon, AreaKind.CIRCLE, circle = ring)
            else if (r.updateAreaShape(m.areaId, polygon, AreaKind.CIRCLE, ring)) m.areaId else null
            cancelTool()
            if (id != null) openArea(id)
        }
    }

    // -- picked, saved

    /** Saves the picked imported area under [name] and opens its panel. */
    fun savePicked(name: String) {
        val c = (ui.mode as? CoverageMode.Picking)?.candidate ?: return
        scope.launch {
            val id = repo().saveAreaOf(name, c.polygon, AreaKind.IMPORTED, c.layerName)
            cancelTool()
            if (id != null) openArea(id)
        }
    }

    /**
     * Uses an area drawn by another layer (a community zone) as a sweep area and opens its panel (where the plan starts).
     * The same zone is saved once: asking again opens the area saved before.
     */
    fun useExternalArea(name: String, polygon: GeoPolygon, sourceLabel: String) {
        scope.launch {
            val saved = areas.firstOrNull { it.kind == AreaKind.IMPORTED.name && it.sourceLabel == sourceLabel && it.name == name.trim() }?.id
            val id = saved ?: repo().saveAreaOf(name, polygon, AreaKind.IMPORTED, sourceLabel)
            cancelTool()
            if (id != null) openArea(id)
        }
    }

    fun openAreas() { ui = ui.copy(areasOpen = true); measureAll() }
    fun closeAreas() { ui = ui.copy(areasOpen = false) }

    fun openArea(id: Long) {
        ui = ui.copy(areasOpen = false)
        setMode(CoverageMode.AreaPanel(id))
        scope.launch { measureOpenArea() }
    }

    fun closeArea() = setMode(CoverageMode.Idle)

    fun deleteArea(id: Long) {
        scope.launch {
            repo().deleteArea(id)
            withContext(Dispatchers.IO) { runCatching { terrain.forget(id) } } // the elevation copy kept for the area
            val m = ui.mode
            if ((m as? CoverageMode.AreaPanel)?.id == id || (m as? CoverageMode.Planning)?.areaId == id) { ui = ui.copy(plan = null); setMode(CoverageMode.Idle) }
        }
    }

    fun renameArea(id: Long, name: String) = scope.launch { repo().renameArea(id, name) }

    fun duplicateArea(id: Long, name: String) = scope.launch { repo().duplicateArea(id, name) }

    /** Shows the area on the map: its outline and the camera on it. */
    fun showArea(id: Long) {
        val polygon = areas.firstOrNull { it.id == id }?.let { PolygonCodec.decode(it.polygon) } ?: return
        showBounds(polygon)
        if (areas.none { it.sweepActive }) {
            plugin.setAreaFill(CoverageGeoJson.areaFill(polygon))
            plugin.setAreaOutline(CoverageGeoJson.areaOutline(polygon))
        }
    }

    private fun showBounds(polygon: GeoPolygon) {
        val b = CoverageRepository.boxOf(polygon)
        // Pad by 15 % so the area is not under the cards.
        val dLat = (b.north - b.south) * 0.15 + 1e-5
        val dLon = (if (b.west <= b.east) b.east - b.west else 0.0) * 0.15 + 1e-5
        runCatching { flyTo(GeoBounds((b.south - dLat).coerceAtLeast(-90.0), (b.west - dLon).coerceAtLeast(-180.0), (b.north + dLat).coerceAtMost(90.0), (b.east + dLon).coerceAtMost(180.0))) }
    }

    /** Measures every saved area (one at a time) for the list's percent covered; cheap after the first time. */
    fun measureAll() {
        scope.launch {
            for (a in areas) {
                val polygon = PolygonCodec.decode(a.polygon) ?: continue
                val result = runCatchingCancellable { repo().measure(polygon, null, remoteLookup()) }.getOrNull() ?: continue
                ui = ui.copy(areas = ui.areas.map { if (it.id == a.id) it.copy(percent = result.percent) else it })
            }
        }
    }

    // ---- plan preview

    fun openPlan(id: Long) {
        val area = areas.firstOrNull { it.id == id } ?: return
        val polygon = PolygonCodec.decode(area.polygon) ?: return
        showBounds(polygon)
        val opts = PlanOptions(SweepMode.AUTO, SweepPlanning.defaultSpacing(ui.footprintM), null, countEarlier = false)
        ui = ui.copy(plan = PlanUi(id, area.name, Geo.areaM2(polygon), opts), sweepFailed = false, sweepTooBig = false)
        setMode(CoverageMode.Planning(id))
        planJob?.cancel()
        planJob = scope.launch {
            val t = runCatchingCancellable { terrain.cached(id, polygon, area.elevationSamples) }.getOrDefault(TerrainLoad(null, null))
            updatePlan { it.copy(terrain = t) }
            applySteepDefault(polygon)
            recomputePlan()
        }
    }

    private fun updatePlan(f: (PlanUi) -> PlanUi) { ui.plan?.let { ui = ui.copy(plan = f(it)) } }

    fun setPlanMode(mode: SweepMode) { updatePlan { it.copy(options = it.options.copy(mode = mode)) }; schedulePlan() }
    fun setPlanSpacing(m: Float) { updatePlan { it.copy(options = it.options.copy(spacingM = m.coerceIn(1f, 20f))) }; schedulePlan() }
    fun setPlanBearing(deg: Float?) { updatePlan { it.copy(options = it.options.copy(bearingDeg = deg?.let { d -> ((d % 180f) + 180f) % 180f })) }; schedulePlan() }
    fun setPlanCountEarlier(on: Boolean) { updatePlan { it.copy(options = it.options.copy(countEarlier = on)) } }

    private fun schedulePlan() {
        planJob?.cancel()
        planJob = scope.launch { delay(120); recomputePlan() }
    }

    /** "Get elevation for this area": fetches (or reads) the elevation data, then plans again. */
    fun fetchElevation() {
        val p = ui.plan ?: return
        val area = areas.firstOrNull { it.id == p.areaId } ?: return
        val polygon = PolygonCodec.decode(area.polygon) ?: return
        updatePlan { it.copy(fetching = true, fetchFailure = null, fetchProgress = null) }
        planJob?.cancel()
        planJob = scope.launch {
            val t = runCatchingCancellable { terrain.fetch(p.areaId, polygon, area.elevationSamples) { src -> updatePlan { it.copy(fetchProgress = src) } } }
                .getOrDefault(TerrainLoad(null, null, ElevationFailure.OFFLINE))
            updatePlan { it.copy(terrain = if (t.dem != null) t else it.terrain, fetching = false, fetchProgress = null, fetchFailure = t.failure ?: if (t.dem == null) ElevationFailure.NO_DATA else null) }
            applySteepDefault(polygon)
            recomputePlan()
        }
    }

    /**
     * Steep ground (mean slope of [STEEP_MEAN_DEG] or more) with elevation loaded: lines that ignore the slope make a dump a hard
     * climb, so Automatic (which picks along-slope or contour lines there) is preselected, and the preview says so in one line.
     */
    private suspend fun applySteepDefault(polygon: GeoPolygon) {
        val p = ui.plan ?: return
        val dem = p.terrain.dem ?: return
        val slope = withContext(Dispatchers.Default) { TerrainSweepPlanner.meanSlopeDeg(polygon, dem, p.options.spacingM.toDouble()) } ?: return
        if (slope < STEEP_MEAN_DEG) { updatePlan { it.copy(steepNote = false) }; return }
        updatePlan { it.copy(options = it.options.copy(mode = SweepMode.AUTO), steepNote = true) }
    }

    private suspend fun recomputePlan() {
        val p = ui.plan ?: return
        val area = areas.firstOrNull { it.id == p.areaId } ?: return
        val polygon = PolygonCodec.decode(area.polygon) ?: return
        updatePlan { it.copy(computing = true) }
        val covered = runCatchingCancellable { UnionCoverage(listOf(repo().lookupFor(polygon, null), remoteLookup())) }.getOrNull()
        val near = position?.let { GeoPoint(it.lat, it.lon) }
        // In an outing the carried lines must fit what is left of the shared plan's parameter string after our own keys.
        val budget = if (ui.inOuting) PlanParams.MAX_BYTES - PlanParams(p.areaName, 999, SweepMode.FOLLOW_CONTOURS.name, true).encode().toByteArray().size - "\np=".length else null
        val c = withContext(Dispatchers.Default) { SweepPlanning.compute(polygon, p.options, p.terrain, near, ui.inOuting, covered, budget) }
        val percent = runCatchingCancellable { repo().measure(polygon, null, remoteLookup()).percent }.getOrNull()
        updatePlan { it.copy(computation = c, computing = false, coveredPercent = percent) }
        val plan = c.preview?.plan
        if (plan == null) {
            plugin.setSweepLines(GeoJsonBuilder.EMPTY); plugin.setSweepEnds(GeoJsonBuilder.EMPTY)
        } else {
            val n = plan.lines.size
            val states = List(n) { if (it == 0) app.fieldtick.map.SweepLineState.NEXT else app.fieldtick.map.SweepLineState.TODO }
            plugin.setSweepLines(withContext(Dispatchers.Default) { CoverageGeoJson.sweepLines(plan, states, IntArray(n) { colors.me }) })
            plugin.setSweepEnds(CoverageGeoJson.sweepNextEnds(plan, 0, colors.me))
        }
        plugin.setAreaFill(CoverageGeoJson.areaFill(polygon))
        plugin.setAreaOutline(CoverageGeoJson.areaOutline(polygon))
    }

    fun closePlan() {
        val id = ui.plan?.areaId
        planJob?.cancel()
        ui = ui.copy(plan = null)
        if (id != null) openArea(id) else setMode(CoverageMode.Idle)
        plugin.setSweepLines(GeoJsonBuilder.EMPTY)
        plugin.setSweepEnds(GeoJsonBuilder.EMPTY)
        kick.trySend(Unit) // a running sweep draws its own lines again
    }

    // ---- sweep

    /**
     * Starts the planned sweep. Alone: right away. In an outing the plan is *proposed*: it starts here at once and the other
     * members are asked; the plan is shared as whole numbers (spacing in metres, bearing in degrees) so every phone generates
     * the same lines, with the area's name, the time and the mode in its params.
     */
    fun startPlanned() {
        val p = ui.plan ?: return
        val preview = p.computation?.preview ?: return
        val plan = preview.plan
        scope.launch {
            val g = group.value
            val r = repo()
            val area = r.areas().firstOrNull { it.id == p.areaId } ?: return@launch
            val polygon = PolygonCodec.decode(area.polygon) ?: return@launch
            if (g == null) {
                val near = position?.let { GeoPoint(it.lat, it.lon) }
                // Whatever the planner produced is stored as it is (contours, along-slope lines with their heights, the flat-ground
                // fallback of contours); only plain straight lines without elevation are regenerated from spacing and direction.
                val started = if (plan.mode != SweepMode.STRAIGHT || plan.terrain != null) r.startSweepPlan(p.areaId, plan, near, p.options.countEarlier)
                else r.startSweep(p.areaId, plan.spacingM, plan.bearingDeg, near, countEarlier = p.options.countEarlier)
                finishStart(started != null, plan.spacingM.toFloat())
                return@launch
            }
            val spacing = plan.spacingM.roundToInt().coerceIn(1, 20)
            val bearing = plan.bearingDeg.roundToInt().mod(180)
            // The shared plan carries one ring (at most 500 points), so holes are not part of a group sweep; every phone, this one too,
            // runs the lines regenerated from the plan as it comes back, never from its own area.
            val ring = if (polygon.outer.size > BoundaryRecorder.MAX_POINTS) BoundaryWalk.simplifyClosed(polygon.outer, 0.5, BoundaryRecorder.MAX_POINTS) else polygon.outer
            val shared = GeoPolygon(ring)
            // The shared plan carries the generated lines (compact polylines in params key `p`), so a phone that joined in the field
            // needs no elevation data and every phone walks identical lines, whatever planner version it runs. If a straight plan
            // does not fit it is regenerated from the whole-number spacing and direction; contours cannot be, so they do not start.
            val contours = plan.mode == SweepMode.FOLLOW_CONTOURS
            val mode = if (plan.mode == SweepMode.AUTO) SweepMode.STRAIGHT.name else plan.mode.name
            val base = PlanParams(area.name, SweepPlanning.minutesOf(plan), mode, p.options.countEarlier)
            val budget = PlanParams.MAX_BYTES - base.encode().toByteArray().size - "\np=".length
            val carried = app.fieldtick.model.coverage.SweepPlanCodec.encode(plan.copy(spacingM = spacing.toDouble(), bearingDeg = bearing.toDouble()), shared.outer.first(), budget)
            val regenerated = if (carried == null && !contours) (app.fieldtick.model.coverage.SweepPlanner.plan(shared, spacing.toDouble(), bearing.toDouble(), null) as? app.fieldtick.model.coverage.SweepResult.Ok)?.plan else null
            if (carried == null && regenerated == null) { ui = ui.copy(sweepFailed = true, sweepTooBig = true); return@launch }
            val params = if (carried != null) base.copy(extra = mapOf("p" to carried.text)).encode() else base.encode()
            val lineCount = carried?.plan?.lines?.size ?: regenerated!!.lines.size
            val planId = java.util.UUID.randomUUID().toString()
            try {
                g.publishPlan(GroupSweepPlan(planId, shared, spacing, bearing, lineCount, params, myId().hex))
            } catch (e: app.fieldtick.group.SweepPlanTooDetailedException) {
                ui = ui.copy(sweepFailed = true, sweepTooBig = true) // too detailed even compressed and split: wider spacing
                return@launch
            }
            finishStart(true, spacing.toFloat())
        }
    }

    private suspend fun finishStart(ok: Boolean, spacingM: Float) {
        ui = ui.copy(sweepFailed = !ok, sweepTooBig = false)
        if (ok) {
            updatePrefs { it.copy(sweepSpacingM = spacingM) }
            ui = ui.copy(plan = null)
            plugin.setSweepLines(GeoJsonBuilder.EMPTY)
            plugin.setSweepEnds(GeoJsonBuilder.EMPTY)
            setMode(CoverageMode.Idle)
        }
        kick.trySend(Unit)
    }

    // -- group proposals

    private fun runningInfo(): RunningSweep? = areas.firstOrNull { it.sweepActive }?.let { RunningSweep(it.name, it.groupPlanId) }

    private suspend fun onGroupPlan(plan: GroupSweepPlan?) {
        when (val e = proposals.onPlan(plan, members.firstOrNull { it.isMe }?.id?.hex, runningInfo())) {
            is ProposalEffect.Adopt -> adoptGroupPlan(e.plan)
            is ProposalEffect.Prompt -> refreshProposal()
            ProposalEffect.Nothing -> refreshProposal()
        }
    }

    /** Rebuilds the list of declined proposals (names change as the roster fills in). */
    private fun refreshDeclined() {
        val list = proposals.declinedList().map { d ->
            DeclinedUi(
                d.plan.planId, members.firstOrNull { it.id.hex == d.plan.proposerHex }?.name.orEmpty(),
                d.plan.meta.name.ifBlank { groupAreaName }, d.plan.lineCount, d.declinedAtMs, d.replaced,
            )
        }
        if (list != ui.declined) ui = ui.copy(declined = list, declinedOpen = ui.declinedOpen && list.isNotEmpty())
    }

    /** Rebuilds the prompt from the tracker's pending proposal (names change as the roster fills in). */
    private fun refreshProposal() {
        refreshDeclined()
        val plan = proposals.pending
        if (plan == null) { if (ui.proposal != null) ui = ui.copy(proposal = null); return }
        val meta = plan.meta
        val proposer = members.firstOrNull { it.id.hex == plan.proposerHex }?.name.orEmpty()
        val prev = ui.proposal?.takeIf { it.planId == plan.planId }
        ui = ui.copy(
            proposal = ProposalUi(
                plan.planId, proposer, meta.name.ifBlank { groupAreaName }, plan.lineCount, meta.etaMinutes,
                previewing = prev?.previewing ?: false, replacing = prev?.replacing,
                accepted = group.value?.participants?.value?.let { part -> members.filter { it.id in part }.map { it.name.ifBlank { it.id.hex.take(4) } } }.orEmpty(),
            ),
        )
    }

    fun acceptProposal() {
        when (val r = proposals.accept(runningInfo())) {
            is AcceptResult.NeedsConfirmation -> ui.proposal?.let { ui = ui.copy(proposal = it.copy(replacing = r.runningName)) }
            is AcceptResult.Adopt -> startAdopt(r.plan)
            AcceptResult.NoProposal -> Unit
        }
    }

    fun confirmReplace() {
        val r = proposals.confirmAccept()
        if (r is AcceptResult.Adopt) startAdopt(r.plan)
    }

    fun cancelReplace() { ui.proposal?.let { ui = ui.copy(proposal = it.copy(replacing = null)) } }

    /** "Not now": the current sweep stays; this plan is not offered again. */
    fun declineProposal() {
        proposals.pending?.let { p -> scope.launch { runCatchingCancellable { group.value?.acceptPlan(p.planId, false) } } }
        proposals.decline()
        endProposalPreview()
        ui = ui.copy(undoPlanId = proposals.lastDeclined)
        refreshProposal()
    }

    /** "Undo" after "Not now": the proposal is offered again. */
    fun undoDecline() {
        val id = ui.undoPlanId
        ui = ui.copy(undoPlanId = null)
        if (id != null && proposals.reopen(id)) refreshProposal() else refreshDeclined()
    }

    fun dismissUndo() { if (ui.undoPlanId != null) ui = ui.copy(undoPlanId = null) }

    fun toggleDeclined() { ui = ui.copy(declinedOpen = !ui.declinedOpen) }

    /**
     * "Declined sweep proposals" on the Group screen: the map opens with the list expanded and the camera on the proposed areas
     * (e2e round 2: it stayed wherever it was, once hundreds of km away).
     */
    fun openDeclined() {
        if (ui.declined.isEmpty()) return
        ui = ui.copy(declinedOpen = true)
        val open = proposals.declinedList().filter { !it.replaced }.ifEmpty { proposals.declinedList() }
        DeclinedFraming.bounds(open.map { CoverageRepository.boxOf(it.plan.polygon).let { b -> GeoBounds(b.south, b.west, b.north, b.east) } })?.let { b -> runCatching { flyTo(b) } }
    }

    /** "Accept" in the declined list: the normal accept flow (a running sweep asks before it is replaced). */
    fun acceptDeclined(planId: String) {
        endDeclinedPreview()
        when (val r = proposals.acceptDeclined(planId, runningInfo())) {
            is AcceptResult.NeedsConfirmation -> { refreshProposal(); ui.proposal?.let { ui = ui.copy(proposal = it.copy(replacing = r.runningName)) } }
            is AcceptResult.Adopt -> { startAdopt(r.plan); refreshDeclined() }
            AcceptResult.NoProposal -> refreshDeclined()
        }
    }

    /** Shows a declined plan's lines on the map and the camera on them (or hides them). */
    fun previewDeclined(planId: String, on: Boolean) {
        endDeclinedPreview()
        if (!on) return
        val plan = proposals.declinedList().firstOrNull { it.plan.planId == planId }?.plan ?: return
        val lines = (app.fieldtick.model.coverage.SweepPlanner.plan(plan.polygon, plan.spacingM.toDouble(), plan.bearingDeg.toDouble(), null) as? app.fieldtick.model.coverage.SweepResult.Ok)?.plan ?: return
        showBounds(plan.polygon)
        val n = lines.lines.size
        plugin.setAreaFill(CoverageGeoJson.areaFill(plan.polygon))
        plugin.setAreaOutline(CoverageGeoJson.areaOutline(plan.polygon))
        plugin.setSweepLines(CoverageGeoJson.sweepLines(lines, List(n) { app.fieldtick.map.SweepLineState.TODO }, IntArray(n) { colors.others.firstOrNull() ?: colors.area }))
        ui = ui.copy(declinedPreview = planId)
    }

    private fun endDeclinedPreview() {
        if (ui.declinedPreview == null) return
        plugin.setSweepLines(GeoJsonBuilder.EMPTY)
        if (areas.none { it.sweepActive }) { plugin.setAreaFill(GeoJsonBuilder.EMPTY); plugin.setAreaOutline(GeoJsonBuilder.EMPTY) }
        ui = ui.copy(declinedPreview = null)
        kick.trySend(Unit)
    }

    private fun startAdopt(plan: GroupSweepPlan) {
        scope.launch { runCatchingCancellable { group.value?.acceptPlan(plan.planId, true) } }
        endProposalPreview()
        // the accepted sweep's area in view, wherever the map was (also after accepting from the declined list)
        showBounds(plan.polygon)
        scope.launch { adoptGroupPlan(plan) }
        ui = ui.copy(proposal = null)
    }

    /** Shows the proposed lines and area on the map, and the camera on them. */
    fun previewProposal(on: Boolean) {
        val prop = ui.proposal ?: return
        val plan = proposals.pending ?: return
        if (!on) { endProposalPreview(); ui = ui.copy(proposal = prop.copy(previewing = false)); return }
        val lines = (app.fieldtick.model.coverage.SweepPlanner.plan(plan.polygon, plan.spacingM.toDouble(), plan.bearingDeg.toDouble(), null) as? app.fieldtick.model.coverage.SweepResult.Ok)?.plan ?: return
        showBounds(plan.polygon)
        val n = lines.lines.size
        plugin.setAreaFill(CoverageGeoJson.areaFill(plan.polygon))
        plugin.setAreaOutline(CoverageGeoJson.areaOutline(plan.polygon))
        plugin.setSweepLines(CoverageGeoJson.sweepLines(lines, List(n) { app.fieldtick.map.SweepLineState.TODO }, IntArray(n) { colors.others.firstOrNull() ?: colors.area }))
        ui = ui.copy(proposal = prop.copy(previewing = true))
    }

    private fun endProposalPreview() {
        if (ui.proposal?.previewing != true) return
        plugin.setSweepLines(GeoJsonBuilder.EMPTY)
        if (areas.none { it.sweepActive }) { plugin.setAreaFill(GeoJsonBuilder.EMPTY); plugin.setAreaOutline(GeoJsonBuilder.EMPTY) }
        kick.trySend(Unit)
    }

    /** Runs the outing's plan here: reuses the saved area that carries its id, else saves the polygon under the plan's name. */
    private suspend fun adoptGroupPlan(plan: GroupSweepPlan, countEarlier: Boolean = plan.meta.countEarlier) {
        val r = repo()
        if (areas.any { it.sweepActive && it.groupPlanId == plan.planId }) return
        val name = plan.meta.name.ifBlank { groupAreaName }
        val adopted = r.adoptGroupPlan(plan, name, countEarlier)
        if (adopted == null) ui = ui.copy(sweepFailed = true) else kick.trySend(Unit)
    }

    /** "End sweep": ask first, showing what has been done so far. "Resume later" ([dismissEnd]) leaves the sweep running and saved. */
    fun askStopSweep() {
        val st = ui.sweep ?: return
        scope.launch { ui = ui.copy(endSweep = summaryOf(st, ended = false)) }
    }

    fun dismissEnd() { if (ui.endSweep != null) ui = ui.copy(endSweep = null) }

    private suspend fun summaryOf(st: SweepStatus, ended: Boolean): SweepSummary {
        val since = st.startedWallMs
        val hi = since?.let { runCatchingCancellable { repo().sweepHighlights(it) }.getOrNull() }
        val view = lastView
        val done = view?.states?.count { it == SweepLineState.DONE } ?: st.doneMine
        return SweepSummary(
            areaId = st.areaId, areaName = st.areaName, percent = st.overallPercent, linesDone = done, linesTotal = st.totalLines,
            durationMs = since?.let { (nowMs() - it).coerceAtLeast(0) }, finds = hi?.finds ?: 0, peakMicroSvH = hi?.peakMicroSvH,
            ended = ended,
        )
    }

    /** After the summary: start the ended sweep again, counting what was walked. */
    fun continueSweep() {
        val ended = ui.endSweep?.takeIf { it.ended && it.canContinue } ?: return
        // A group sweep: re-join the outing's plan (my part of its lines, what was walked counted). Not possible once the outing moved on.
        val groupPlan = endedGroupPlan?.takeIf { group.value?.plan?.value?.planId == it.planId }
        if (groupPlan != null) {
            scope.launch {
                ui = ui.copy(endSweep = null)
                adoptGroupPlan(groupPlan, countEarlier = true)
            }
            return
        }
        val plan = endedPlan ?: return
        scope.launch {
            ui = ui.copy(endSweep = null)
            val near = position?.let { GeoPoint(it.lat, it.lon) }
            val started = repo().startSweepPlan(ended.areaId, plan, near, countEarlier = true)
            if (started == null) ui = ui.copy(sweepFailed = true)
            kick.trySend(Unit)
        }
    }

    fun stopSweep() {
        val st = ui.sweep
        val plan = lastPlan
        val runningPlanId = areas.firstOrNull { it.sweepActive }?.groupPlanId
        val ownSweep = runningPlanId == null
        val groupPlan = runningPlanId?.let { id -> group.value?.plan?.value?.takeIf { it.planId == id } }
        scope.launch {
            val summary = st?.let { summaryOf(it, ended = true).copy(canContinue = (ownSweep && plan != null) || groupPlan != null) }
            endedPlan = plan.takeIf { ownSweep }
            endedGroupPlan = groupPlan
            // A group plan the user stops is not adopted again; a newer plan of the outing starts normally.
            proposals.stopped(areas.firstOrNull { it.sweepActive }?.groupPlanId)
            repo().stopSweep()
            tracker = null
            // The key must go with the tracker: starting the same area again gives the same key, and a stale key kept the tracker null.
            trackerKey = null
            lastPlan = null
            lastView = null
            passed = emptySet()
            passedFor = null
            passedStore.clear()
            plugin.setSweepLines(GeoJsonBuilder.EMPTY)
            plugin.setSweepEnds(GeoJsonBuilder.EMPTY)
            plugin.setAreaFill(GeoJsonBuilder.EMPTY)
            plugin.setAreaOutline(GeoJsonBuilder.EMPTY)
            plugin.selectedLine = null
            ui = ui.copy(sweep = null, line = null, endSweep = summary)
            // A proposal that arrived while this sweep was running is still waiting.
            onGroupPlan(group.value?.plan?.value)
        }
    }

    fun dismissSweepFailure() { ui = ui.copy(sweepFailed = false) }

    // -- claims

    /** A tap on a sweep line in an outing: select it and offer "I'll take this line" / "Release". */
    fun onLineTapped(index: Int): Boolean {
        if (areas.none { it.sweepActive } || group.value == null || ui.sweep == null) return false
        val plan = lastPlan ?: return false
        if (index !in plan.lines.indices) return false
        plugin.selectedLine = index
        ui = ui.copy(line = lineUi(index, plan))
        return true
    }

    private fun lineUi(index: Int, plan: SweepPlan): LineUi {
        val me = myId()
        val g = group.value
        val claims = g?.claims?.value.orEmpty()
        val done = SweepProgress.withPassed(lastFractions, passed).getOrElse(index) { 0.0 } >= SweepProgress.DONE_FRACTION
        val owner = LineClaims.ownerOf(index, lastAssignment)
        val ownerName = members.firstOrNull { it.id == owner }?.name
        return LineUi(
            index, plan.lines.size, plan.lines[index].lengthM, ownerName?.ifBlank { null }, owner == me,
            LineClaims.actionFor(index, done, lastAssignment, claims, me), done,
        )
    }

    fun claimSelectedLine(claim: Boolean) {
        val line = ui.line ?: return
        val g = group.value ?: return
        val planId = areas.firstOrNull { it.sweepActive }?.groupPlanId ?: return
        scope.launch {
            g.claimLine(planId, line.index, claim)
            kick.trySend(Unit)
        }
    }

    fun closeLine() { plugin.selectedLine = null; ui = ui.copy(line = null) }

    // ---- internals

    private fun setMode(m: CoverageMode) {
        ui = ui.copy(areasOpen = ui.areasOpen && m is CoverageMode.Idle, mode = m, panelCoverage = if (m is CoverageMode.AreaPanel) ui.panelCoverage else null)
        val draft = when (m) {
            is CoverageMode.Editing -> CoverageGeoJson.draft(m.editor.points.map { LatLon(it.lat, it.lon) }, colors.area, showVertices = false)
            is CoverageMode.Picking -> m.candidate?.let { CoverageGeoJson.areaOutline(it.polygon, colors.area) } ?: GeoJsonBuilder.EMPTY
            is CoverageMode.CircleTool -> m.center?.let { c -> CircleArea.polygon(c, m.radiusM)?.let { CoverageGeoJson.areaOutline(it, colors.area) } } ?: GeoJsonBuilder.EMPTY
            is CoverageMode.Walking -> if (m.recording) null else GeoJsonBuilder.EMPTY
            else -> GeoJsonBuilder.EMPTY
        }
        if (draft != null) plugin.setDraft(draft)
        val sweeping = areas.any { it.sweepActive }
        // The area being shaped, filled, so its extent reads at a glance.
        val shaped: GeoPolygon? = when (m) {
            is CoverageMode.Editing -> m.editor.polygon
            is CoverageMode.CircleTool -> m.center?.let { CircleArea.polygon(it, m.radiusM) }
            is CoverageMode.AreaPanel -> areas.firstOrNull { it.id == m.id }?.let { PolygonCodec.decode(it.polygon) }
            else -> null
        }
        if (m is CoverageMode.Planning) return
        if (shaped != null && (!sweeping || m is CoverageMode.Editing || m is CoverageMode.CircleTool)) {
            plugin.setAreaFill(CoverageGeoJson.areaFill(shaped)); plugin.setAreaOutline(if (m is CoverageMode.AreaPanel) CoverageGeoJson.areaOutline(shaped) else GeoJsonBuilder.EMPTY)
        } else if (!sweeping) {
            plugin.setAreaFill(GeoJsonBuilder.EMPTY)
            plugin.setAreaOutline(GeoJsonBuilder.EMPTY)
        }
    }

    private fun params() = CoverageParams(footprintRadiusM = ui.footprintM.toDouble())

    private fun myId(): MemberId = members.firstOrNull { it.isMe }?.id ?: ME

    private fun colorOf(memberId: MemberId): Int {
        val i = members.indexOfFirst { it.id == memberId }
        return members.getOrNull(i)?.colourArgb ?: colors.others[(memberId.hex.hashCode() and 0x7fffffff) % colors.others.size]
    }

    /** One round: mark new samples, redraw the coverage of the view, update the sweep. */
    private suspend fun refresh() {
        val r = repo()
        ownPosition()?.takeIf { !it.stale }?.let { if (position == null || it.lat != position?.lat || it.lon != position?.lon) onPosition(it) }
        val g = group.value
        val sid = activeSessionId()
        if (g != null && sid != null && (publishedGroup !== g || publishedSession != sid)) {
            // The outing started after some of this survey was marked: hand over what is already stored (duplicates are harmless).
            val existing = runCatchingCancellable { r.sessionCells(sid) }.getOrNull()
            if (existing != null) {
                if (existing.isNotEmpty()) g.sink.publish(CoverageGrid.GRID_ID, existing)
                publishedGroup = g
                publishedSession = sid
            }
        }
        runCatchingCancellable { r.catchUp(params(), sink = g?.sink, publishSessionId = sid) }
        if (ui.enabled) drawCoverage(r) else if (ui.zoomIn || ui.tooMany) ui = ui.copy(zoomIn = false, tooMany = false)
        val active = areas.firstOrNull { it.sweepActive }
        if (active != null) updateSweep(r, active) else if (ui.sweep != null) ui = ui.copy(sweep = null)
        (ui.mode as? CoverageMode.AreaPanel)?.let { measureOpenArea() }
    }

    private suspend fun drawCoverage(r: CoverageRepository) {
        val v = viewport
        if (v == null) return
        if (v.zoom < MIN_ZOOM) {
            plugin.setCoverage(GeoJsonBuilder.EMPTY)
            ui = ui.copy(zoomIn = true, tooMany = false)
            return
        }
        val b = v.bounds
        val dLat = (b.north - b.south) * 0.25
        val dLon = (b.east - b.west) * 0.25
        val box = CoverageBox(b.south - dLat, b.west - dLon, b.north + dLat, b.east + dLon)
        val mine = r.cells(box, if (ui.allSurveys) null else setOfNotNull(activeSessionId()))
        val sets = ArrayList<CoverageCellSet>()
        sets += CoverageCellSet(mine.cells, colors.me)
        // Members' cells come from the store, so past outings and trips show too; known members keep their colour.
        if (ui.allSurveys) {
            for ((hex, cells) in r.remoteCells(box)) sets += CoverageCellSet(cells, runCatching { colorOf(MemberId(hex)) }.getOrDefault(colors.others[0]))
        }
        val json = withContext(Dispatchers.Default) { CoverageGeoJson.cells(sets) }
        plugin.setCoverage(json)
        ui = ui.copy(zoomIn = false, tooMany = mine.truncated)
    }

    private fun inside(cell: Long, box: CoverageBox): Boolean {
        val c = CoverageGrid.centerOf(cell)
        return c.lat in box.south..box.north && (if (box.west <= box.east) c.lon in box.west..box.east else c.lon >= box.west || c.lon <= box.east)
    }

    private fun remoteLookup(): CoverageLookup {
        if (remote.isEmpty()) return CoverageLookup { false }
        val parts = remote.values.map { SetCoverage(it) }
        return UnionCoverage(parts)
    }

    private suspend fun updateSweep(r: CoverageRepository, active: SurveyArea) {
        val sweep = CoverageRepository.planOf(active)
        if (sweep == null) {
            ui = ui.copy(sweep = null, sweepFailed = true)
            return
        }
        val since = active.sweepStartedWallMs ?: 0L
        val ownSessions = r.sessionsSince(since)
        val own = r.lookupFor(sweep.polygon, ownSessions)
        val lookup = UnionCoverage(listOf(own, remoteLookup()))
        val plan = sweep.plan
        val fractions = withContext(Dispatchers.Default) { SweepProgress.fractions(plan, lookup) }
        val g = group.value
        // The lines are split among the plan's proposer and the members who accepted it (not those who said "Not now").
        val participants = g?.participants?.value?.takeIf { g.plan.value?.planId == active.groupPlanId }
        val roster = members.map { it.id }.filter { participants == null || it in participants }.ifEmpty { listOf(ME) }
        val assignment = SweepSplit.assign(plan.lines.size, roster, g?.claims?.value.orEmpty(), g?.weights?.value.orEmpty())
        if (passedFor != active.id || passedStartedAt != since) {
            passedFor = active.id
            passedStartedAt = since
            passed = passedStore.load(active.id, since)
        }
        lastFractions = fractions
        // The lane I am at the end of right now is done even if the footprint left holes in it.
        position?.let { p -> SweepModel.view(plan, fractions, assignment, myId(), colors.me, colors.done, passed) { colorOf(it) }.next?.let { markPassed(plan, it, GeoPoint(p.lat, p.lon)) } }
        val view = SweepModel.view(plan, fractions, assignment, myId(), colors.me, colors.done, passed) { colorOf(it) }
        lastAssignment = assignment
        lastPlan = plan
        lastFractions = fractions
        lastView = view
        // The cue tracker follows my lines; it is rebuilt when the plan or my share changes.
        val key = Triple(active.id, plan.lines.size, view.order)
        if (key != trackerKey) {
            tracker = SweepCueTracker(plan, view.order)
            trackerKey = key
        }
        val pos = position
        val cues = tracker!!.update(nowMs(), pos?.let { GeoPoint(it.lat, it.lon) }, fractions, passed)
        if (ui.audioCues) cues.forEach(::speakCue)

        plugin.setAreaFill(CoverageGeoJson.areaFill(sweep.polygon))
        plugin.setAreaOutline(CoverageGeoJson.areaOutline(sweep.polygon))
        val linesJson = withContext(Dispatchers.Default) { CoverageGeoJson.sweepLines(plan, view.states, view.colors) }
        plugin.setSweepLines(linesJson)
        plugin.setSweepEnds(CoverageGeoJson.sweepNextEnds(plan, view.next, colors.me))
        val next = view.next?.let { plan.lines.getOrNull(it) }
        ui = ui.copy(
            sweepFailed = false,
            sweep = SweepStatus(
                areaId = active.id,
                areaName = active.name,
                totalLines = plan.lines.size,
                myLines = view.order.size,
                doneMine = view.doneMine,
                nextOrdinal = view.next?.let { view.order.indexOf(it) + 1 },
                overallPercent = (view.overall * 100).toInt().coerceIn(0, 100),
                lengthLeftM = view.lengthLeftMineM,
                bearingDeg = plan.bearingDeg,
                spacingM = plan.spacingM,
                members = roster.size,
                finished = view.next == null,
                pace = pace.paceAt(nowMs()),
                startedWallMs = active.lastSweptWallMs,
                toNextM = if (pos != null && next != null) Geo.distanceM(pos.lat, pos.lon, next.start.lat, next.start.lon) else null,
                proposerName = active.groupProposerHex?.let { hex -> members.firstOrNull { it.id.hex == hex }?.name.orEmpty() },
                proposedByMe = active.groupProposerHex != null && active.groupProposerHex == members.firstOrNull { it.isMe }?.id?.hex,
            ),
        )
        // The line a claim is about follows the latest split (a claim lands, a member drops out).
        ui.line?.let { sel -> ui = ui.copy(line = lineUi(sel.index, plan)) }
    }

    private fun speakCue(c: SweepCue) {
        speak(
            when (c) {
                is SweepCue.NextLine -> GuidanceSpeech.SweepNextLine(c.ordinal, c.total, c.ring, c.deltaM)
                is SweepCue.OffLine -> GuidanceSpeech.SweepOffLine(c.offsetM.toInt().coerceAtLeast(1), c.lineIsOnRight)
                SweepCue.BackOnLine -> GuidanceSpeech.SweepBackOnLine
                SweepCue.AllDone -> GuidanceSpeech.SweepAllDone
            },
        )
    }

    /** Percent covered of the open area's panel (my surveys and the group's). */
    private suspend fun measureOpenArea() {
        val id = (ui.mode as? CoverageMode.AreaPanel)?.id ?: return
        val area = areas.firstOrNull { it.id == id } ?: return
        val polygon = PolygonCodec.decode(area.polygon) ?: return
        val result = runCatchingCancellable { repo().measure(polygon, null, remoteLookup()) }.getOrNull() ?: return
        ui = ui.copy(panelCoverage = result, areas = ui.areas.map { if (it.id == id) it.copy(percent = result.percent) else it })
    }

    private fun SurveyArea.toRow(): AreaRow {
        val polygon = PolygonCodec.decode(polygon)
        // A circle shows the exact area of its radius, like the circle tool does (its saved ring is a 48-gon, 0.6 % smaller).
        val circleArea = circleRadiusM?.takeIf { it > 0.0 && AreaKind.of(kind) == AreaKind.CIRCLE }?.let { Math.PI * it * it }
        return AreaRow(id, name, sourceLabel, circleArea ?: polygon?.let { Geo.areaM2(it) } ?: 0.0, sweepActive, ui.areas.firstOrNull { it.id == id }?.percent, AreaKind.of(kind), lastSweptWallMs, polygon?.outer?.takeIf { it.isNotEmpty() }?.let { o -> app.fieldtick.map.GeoBounds(o.minOf { it.lat }, o.minOf { it.lon }, o.maxOf { it.lat }, o.maxOf { it.lon }).takeIf { it.isValid } })
    }

    companion object {
        /** Member id of this phone when no outing runs (the sweep is split among exactly one member). */
        val ME = MemberId("0".repeat(32))
        const val MIN_ZOOM = 14.0
        /** Mean slope from which Automatic is preselected and explained (the planner's own flat/steep line for Automatic). */
        const val STEEP_MEAN_DEG = TerrainSweepPlanner.AUTO_FLAT_MEAN_DEG
        const val MIN_AREA_M2 = 20.0
        /** A boundary walk that ends farther than this from where it began gets a note in the editor. */
        const val WALK_OPEN_END_M = 15.0
        const val MAX_REMOTE_CELLS = 600_000
        const val NAV_TICK_MS = 1_000L
    }
}
