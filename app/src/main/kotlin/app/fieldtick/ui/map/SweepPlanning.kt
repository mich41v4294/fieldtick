package app.fieldtick.ui.map

import app.fieldtick.model.coverage.CoverageLookup
import app.fieldtick.model.coverage.GeoPoint
import app.fieldtick.model.coverage.GeoPolygon
import app.fieldtick.model.coverage.SweepMode
import app.fieldtick.model.coverage.SweepPlan
import app.fieldtick.model.coverage.SweepPlanCodec
import app.fieldtick.model.coverage.SweepPlanner
import app.fieldtick.model.coverage.SweepProgress
import app.fieldtick.model.coverage.SweepResult
import app.fieldtick.model.terrain.DemGrid
import app.fieldtick.model.terrain.SweepRequest
import app.fieldtick.model.terrain.TerrainInfo
import app.fieldtick.model.terrain.TerrainSweepPlanner
import kotlin.math.roundToInt

/** What the user chose in the plan preview. */
internal data class PlanOptions(
    val mode: SweepMode = SweepMode.AUTO,
    val spacingM: Float = 4f,
    /** Direction of straight lines in degrees; null = automatic. */
    val bearingDeg: Float? = null,
    /** Surveys recorded before the start count towards the lines. */
    val countEarlier: Boolean = false,
)

/** Why a mode cannot be chosen. */
internal enum class ModeReason { NO_ELEVATION, TOO_BIG_FOR_GROUP, FAILED }

/** One entry of the mode picker. */
internal data class ModeChoice(
    val mode: SweepMode,
    val available: Boolean,
    val reason: ModeReason? = null,
    val lines: Int = 0,
    val lengthM: Double = 0.0,
    val minutes: Int = 0,
)

/** The plan the preview draws and its numbers. */
internal data class PlanPreview(
    val plan: SweepPlan,
    val minutes: Int,
    val terrainLabel: String?,
    val resolutionM: Double?,
    /** Lines whose ground is already covered by earlier surveys and members. */
    val coveredLines: Int,
    /** In an outing: the lines of this style do not fit the shared plan (nothing is started; the UI says why). */
    val tooBigForGroup: Boolean = false,
)

internal data class PlanComputation(
    val choices: List<ModeChoice>,
    val preview: PlanPreview?,
    val failure: SweepResult.Failure?,
    /** Mean slope of the area in degrees when elevation is loaded (Automatic goes by it), else null. */
    val meanSlopeDeg: Double? = null,
)

/**
 * The elevation model is too coarse for contour lines over an area this small: a 30 m cell on a 1 ha dump says nothing about its
 * flanks. True for a contour plan on a model with cells of 15 m or more over an area under [SMALL_AREA_M2] (about 10 ha), i.e.
 * under roughly 12 cells across.
 */
internal fun coarseForContours(info: TerrainInfo?, mode: SweepMode?, areaM2: Double): Boolean =
    info != null && mode == SweepMode.FOLLOW_CONTOURS && info.kind != app.fieldtick.model.terrain.TerrainKind.NATIONAL &&
        info.resolutionM >= 15.0 && areaM2 < SMALL_AREA_M2

internal const val SMALL_AREA_M2 = 100_000.0

/** Why "Get elevation" did not bring the data it was asked for. */
internal enum class ElevationFailure {
    /** No connection (or the service could not be reached): trying again later may help. */
    OFFLINE,
    /** The services answered but none has usable heights here (no coverage, no data in the area). */
    NO_DATA,
    /** The area is too large for one request. */
    TOO_LARGE,
    /** Offline source only: the area has no recorded altitudes (walk its boundary to record them). */
    NO_WALKS,
}

/**
 * Elevation of an area as the planner needs it; null grid = none yet. [failure] is set when the user asked for a fetch that did
 * not succeed (a grid can still be there: the fallback from the user's walks). [savedOnDevice]: a downloaded model is kept on
 * the phone for this area, so the plan works without signal.
 */
internal data class TerrainLoad(
    val dem: DemGrid?,
    val info: TerrainInfo?,
    val failure: ElevationFailure? = null,
    val savedOnDevice: Boolean = false,
)

/** Source of elevation data for an area (the on-device cache, a fetch, the user's own walks). */
internal interface TerrainSource {
    /** The data already on the phone for this area; never touches the network. */
    suspend fun cached(areaId: Long, polygon: GeoPolygon, walkSamples: String?): TerrainLoad

    /**
     * Fetches elevation for the area (the user pressed "Get elevation"): national model, then coarse worldwide, then the user's walks.
     * [onProgress] gets the name of the source being asked (the terrain module's label, `terrarium` for the coarse tiles).
     */
    suspend fun fetch(areaId: Long, polygon: GeoPolygon, walkSamples: String?, onProgress: (String) -> Unit = {}): TerrainLoad

    /** Forgets what is kept for a deleted area. */
    fun forget(areaId: Long) {}
}

/** Elevation from the altitudes recorded while walking the area's boundary only (no network); the app uses [DemTerrainSource], which ends in this. */
internal object WalksTerrainSource : TerrainSource {
    private fun load(polygon: GeoPolygon, samples: String?): TerrainLoad {
        val grid = app.fieldtick.model.terrain.WalkElevation.grid(app.fieldtick.model.terrain.ElevationSamplesCodec.decode(samples), polygon)
        return if (grid != null) TerrainLoad(grid, app.fieldtick.model.terrain.WalkElevation.INFO) else TerrainLoad(null, null)
    }

    override suspend fun cached(areaId: Long, polygon: GeoPolygon, walkSamples: String?) = load(polygon, walkSamples)
    override suspend fun fetch(areaId: Long, polygon: GeoPolygon, walkSamples: String?, onProgress: (String) -> Unit) = load(polygon, walkSamples).let { if (it.dem == null) it.copy(failure = ElevationFailure.NO_WALKS) else it }
}

/** No elevation source at all (tests): nothing is available, straight lines always are. */
internal object NoTerrainSource : TerrainSource {
    override suspend fun cached(areaId: Long, polygon: GeoPolygon, walkSamples: String?) = TerrainLoad(null, null)
    override suspend fun fetch(areaId: Long, polygon: GeoPolygon, walkSamples: String?, onProgress: (String) -> Unit) = TerrainLoad(null, null, ElevationFailure.OFFLINE)
}

internal object SweepPlanning {
    /**
     * Plans every mode for the picker and the chosen one for the map. [inOuting]: a group sweep shares the generated lines themselves
     * (`SweepPlanCodec`), so every mode works there; spacing and direction are whole numbers to keep the shared plan's header exact.
     */
    fun compute(
        polygon: GeoPolygon,
        opts: PlanOptions,
        terrain: TerrainLoad,
        startNear: GeoPoint?,
        inOuting: Boolean,
        covered: CoverageLookup?,
        /** In an outing: bytes of the shared plan's parameter string left for the carried lines (null = no limit, e.g. alone). */
        sharedLineBudget: Int? = null,
    ): PlanComputation {
        val spacing = if (inOuting) opts.spacingM.roundToInt().toDouble() else opts.spacingM.toDouble()
        val bearing = opts.bearingDeg?.let { if (inOuting) it.roundToInt().toDouble() else it.toDouble() }
        val req = SweepRequest(polygon, spacing, opts.mode, bearing, if (inOuting) null else startNear)
        val previews = TerrainSweepPlanner.previewAll(req, terrain.dem, terrain.info)
        // A shared plan carries its lines in a size-limited string: a style whose lines do not fit cannot start in an outing.
        val tooBig = HashSet<SweepMode>()
        if (inOuting && sharedLineBudget != null) {
            for (p in previews) {
                val plan = p.plan ?: continue
                if (plan.mode == SweepMode.STRAIGHT) continue // plain straight lines are regenerated from whole-number spacing and direction
                if (SweepPlanCodec.encode(plan, polygon.outer.first(), sharedLineBudget) == null) tooBig += p.mode
            }
        }
        val choices = buildList {
            add(ModeChoice(SweepMode.AUTO, available = true))
            for (p in previews) {
                val plan = p.plan
                add(
                    when {
                        plan == null -> ModeChoice(p.mode, false, if (p.failure == SweepResult.Failure.NO_ELEVATION) ModeReason.NO_ELEVATION else ModeReason.FAILED)
                        p.mode in tooBig -> ModeChoice(p.mode, false, ModeReason.TOO_BIG_FOR_GROUP)
                        else -> ModeChoice(p.mode, true, null, plan.lines.size, plan.totalLengthM, minutesOf(plan))
                    },
                )
            }
        }
        // The chosen mode, falling back to straight when it is not available (a stale choice after the data went away).
        val chosen = opts.mode.takeIf { m -> choices.firstOrNull { it.mode == m }?.available == true } ?: SweepMode.AUTO
        val result = TerrainSweepPlanner.plan(req.copy(mode = chosen), terrain.dem, terrain.info)
        val plan = (result as? SweepResult.Ok)?.plan
        val choicesWithAuto = choices.map { c -> if (c.mode == SweepMode.AUTO && plan != null) c.copy(lines = plan.lines.size, lengthM = plan.totalLengthM, minutes = minutesOf(plan)) else c }
        val slope = TerrainSweepPlanner.meanSlopeDeg(polygon, terrain.dem, spacing)
        if (plan == null) return PlanComputation(choicesWithAuto, null, result as? SweepResult.Failure, slope)
        val coveredLines = covered?.let { cov -> SweepProgress.fractions(plan, cov).count { it >= SweepProgress.DONE_FRACTION } } ?: 0
        return PlanComputation(
            choicesWithAuto,
            PlanPreview(plan, minutesOf(plan), plan.terrain?.label, plan.terrain?.resolutionM, coveredLines, tooBigForGroup = plan.mode in tooBig),
            null,
            slope,
        )
    }

    fun minutesOf(plan: SweepPlan): Int {
        val seconds = if (plan.estimatedSeconds > 0) plan.estimatedSeconds else TerrainSweepPlanner.estimateSeconds(plan.lines, null)
        return (seconds / 60.0).roundToInt().coerceAtLeast(1)
    }

    /** Default spacing from the detector's reach: the strip it covers is twice its radius, so lines at two thirds of that overlap by a third. */
    fun defaultSpacing(footprintM: Float): Float = (footprintM * 4f / 3f).coerceIn(1f, 20f).let { (it * 2).roundToInt() / 2f }

    /** The fastest way to read "12 lines, about 40 min" for a plan. */
    fun roundMinutes(minutes: Int): Int = if (minutes < 10) minutes else ((minutes + 2) / 5) * 5
}

/**
 * Whether the manual line direction has an effect: the planner uses it for straight lines only (also when Automatic resolves to
 * them, e.g. on flat ground); along the slope and around the contours the terrain decides. [planned] is the mode of the plan shown
 * (null before the first one is computed: then only the chosen mode tells).
 */
internal fun directionApplies(chosen: SweepMode, planned: SweepMode?): Boolean =
    if (planned != null) planned == SweepMode.STRAIGHT else chosen == SweepMode.AUTO || chosen == SweepMode.STRAIGHT
