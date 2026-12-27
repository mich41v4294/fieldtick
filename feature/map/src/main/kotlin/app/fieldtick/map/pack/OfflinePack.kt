package app.fieldtick.map.pack

import app.fieldtick.map.BaseMap
import app.fieldtick.map.GeoBounds
import app.fieldtick.map.MapLayerSelection

enum class StepState { PENDING, RUNNING, DONE, FAILED, SKIPPED }

data class PackStep(
    val kind: PackItemKind,
    val state: StepState = StepState.PENDING,
    /** Bytes stored on the device by this step. */
    val bytes: Long = 0,
    val skip: SkipReason? = null,
    val error: String? = null,
    val detail: String? = null,
) {
    val finished: Boolean get() = state == StepState.DONE || state == StepState.SKIPPED
}

/** How current a finished pack is. Map data and community lists age; the pack stays usable. */
enum class Freshness { FRESH, DUE_SOON, DUE }

/** One saved offline pack: the request, where its parts live and how far the download is. Persisted by [PackStore]. */
data class OfflinePack(
    val id: String,
    val name: String,
    val bounds: GeoBounds,
    val minZoom: Int,
    val maxZoom: Int,
    val baseMapId: String,
    val layers: MapLayerSelection,
    val includeDem: Boolean,
    val includeCommunity: Boolean,
    val savedAreaId: Long?,
    val createdMs: Long,
    val updatedMs: Long,
    /** When every step last finished; null while incomplete. */
    val completedMs: Long?,
    val estimatedBytes: Long,
    /** The MapLibre offline region that holds the tiles. */
    val regionId: Long?,
    /** Key of the elevation copy in `DemCache`. */
    val demKey: String,
    val paused: Boolean,
    /** An update of a finished pack is under way: tiles are re-validated, lists re-fetched. */
    val refreshing: Boolean = false,
    val steps: List<PackStep>,
) {
    val baseMap: BaseMap? get() = BaseMap.byStyleId(baseMapId)
    val storedBytes: Long get() = steps.sumOf { it.bytes }
    val complete: Boolean get() = steps.isNotEmpty() && steps.all { it.finished }
    val failed: Boolean get() = steps.any { it.state == StepState.FAILED }

    /** Fraction of steps finished (a coarse progress; the tile step reports its own detail). */
    val stepsDone: Int get() = steps.count { it.finished }

    fun step(kind: PackItemKind): PackStep? = steps.firstOrNull { it.kind == kind }

    /** The pack set up for an update: every downloading step runs again, the old data stays usable until replaced. */
    fun forRefresh(now: Long): OfflinePack = copy(
        refreshing = true, paused = false, completedMs = null, updatedMs = now,
        steps = steps.map { if (it.state == StepState.SKIPPED) it else it.copy(state = StepState.PENDING, error = null) },
    )

    fun withStep(kind: PackItemKind, f: (PackStep) -> PackStep): OfflinePack =
        copy(steps = steps.map { if (it.kind == kind) f(it) else it })

    fun freshness(now: Long): Freshness {
        val done = completedMs ?: return Freshness.FRESH
        val age = now - done
        return when {
            age >= REFRESH_AFTER_MS -> Freshness.DUE
            age >= REFRESH_AFTER_MS - REMIND_BEFORE_MS -> Freshness.DUE_SOON
            else -> Freshness.FRESH
        }
    }

    /** Epoch ms when a refresh becomes due, or null while incomplete. */
    val refreshDueMs: Long? get() = completedMs?.plus(REFRESH_AFTER_MS)

    companion object {
        const val DAY_MS = 24L * 60 * 60 * 1000

        /** Map tiles and community lists are worth refreshing about every three months. */
        const val REFRESH_AFTER_MS = 90 * DAY_MS
        const val REMIND_BEFORE_MS = 14 * DAY_MS

        fun create(id: String, req: PackRequest, plan: PackPlan, now: Long): OfflinePack = OfflinePack(
            id = id,
            name = req.name,
            bounds = req.bounds,
            minZoom = req.minZoom,
            maxZoom = req.maxZoom,
            baseMapId = req.baseMap.styleId,
            layers = req.layers,
            includeDem = req.includeDem,
            includeCommunity = req.includeCommunity,
            savedAreaId = req.savedAreaId,
            createdMs = now,
            updatedMs = now,
            completedMs = null,
            estimatedBytes = plan.totalBytes,
            regionId = null,
            demKey = req.savedAreaId?.let { "area-$it" } ?: "pack-$id",
            paused = false,
            steps = plan.items.map {
                PackStep(
                    it.kind,
                    state = if (it.included && it.kind != PackItemKind.PLACES && it.kind != PackItemKind.USER_LAYERS) StepState.PENDING else StepState.SKIPPED,
                    skip = it.skip,
                    detail = it.detail,
                )
            },
        )
    }
}
