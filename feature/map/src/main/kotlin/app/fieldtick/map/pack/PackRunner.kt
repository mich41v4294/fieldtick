package app.fieldtick.map.pack

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Outcome of one step of a pack. */
sealed interface StepResult {
    data class Done(val bytes: Long, val detail: String? = null) : StepResult
    data class Skipped(val reason: SkipReason, val detail: String? = null) : StepResult

    /** [retryable]: a network problem worth another try after a pause (otherwise the step stays failed). */
    data class Failed(val message: String, val retryable: Boolean = true) : StepResult
}

/** What the runner delegates to the engines that already exist (MapLibre region, elevation fetch, community loaders). */
interface PackPorts {
    /** Starts or resumes the tile region and returns when it is complete; reports the region id as soon as it exists. Must be resumable by itself. */
    suspend fun mapTiles(pack: OfflinePack, onRegion: (Long) -> Unit): StepResult
    suspend fun dem(pack: OfflinePack): StepResult
    suspend fun community(pack: OfflinePack): StepResult
}

data class RetryPolicy(val maxAttempts: Int = 3, val baseDelayMs: Long = 2_000, val maxDelayMs: Long = 60_000) {
    fun delayFor(attempt: Int): Long = (baseDelayMs shl (attempt - 1).coerceIn(0, 20)).coerceAtMost(maxDelayMs)
}

/**
 * Runs the steps of a pack in order and persists after each, so an interrupted pack (cancelled, process killed,
 * connection lost) continues with the unfinished steps only. Finished steps never run again. A failing step is retried
 * with exponential back-off, then left `FAILED` while the remaining steps still run.
 */
class PackRunner(
    private val store: PackStore,
    private val ports: PackPorts,
    private val now: () -> Long = System::currentTimeMillis,
    private val retry: RetryPolicy = RetryPolicy(),
    private val pause: suspend (Long) -> Unit = { delay(it) },
) {
    /** Runs (or resumes) [packId]. Returns the stored pack afterwards; rethrows cancellation after saving state. */
    suspend fun run(packId: String): OfflinePack? {
        store.update(packId) { it.copy(paused = false, updatedMs = now()) } ?: return null
        PackActivity.active = true
        try {
            for (kind in PackItemKind.entries) {
                val pack = store.get(packId) ?: return null
                val step = pack.step(kind) ?: continue
                if (step.finished) continue
                runStep(packId, kind)
            }
        } finally {
            PackActivity.active = false
        }
        return store.update(packId) { p ->
            p.copy(updatedMs = now(), completedMs = if (p.complete) (p.completedMs ?: now()) else null, refreshing = p.refreshing && !p.complete)
        }
    }

    private suspend fun runStep(packId: String, kind: PackItemKind) {
        store.update(packId) { it.withStep(kind) { s -> s.copy(state = StepState.RUNNING, error = null) } }
        var attempt = 0
        while (true) {
            attempt++
            val pack = store.get(packId) ?: return
            val result = try {
                when (kind) {
                    PackItemKind.MAP_TILES -> ports.mapTiles(pack) { id -> store.update(packId) { it.copy(regionId = id) } }
                    PackItemKind.DEM -> ports.dem(pack)
                    PackItemKind.COMMUNITY -> ports.community(pack)
                    PackItemKind.PLACES, PackItemKind.USER_LAYERS -> StepResult.Skipped(SkipReason.ON_DEVICE)
                }
            } catch (e: CancellationException) {
                withContext(NonCancellable) {
                    store.update(packId) { it.withStep(kind) { s -> s.copy(state = StepState.PENDING) }.copy(paused = true) }
                }
                throw e
            } catch (e: Exception) {
                StepResult.Failed(e.message ?: e.javaClass.simpleName)
            }
            when (result) {
                is StepResult.Done -> {
                    store.update(packId) { it.withStep(kind) { s -> s.copy(state = StepState.DONE, bytes = result.bytes, detail = result.detail ?: s.detail, error = null) } }
                    return
                }
                is StepResult.Skipped -> {
                    store.update(packId) { it.withStep(kind) { s -> s.copy(state = StepState.SKIPPED, skip = result.reason, detail = result.detail ?: s.detail, error = null) } }
                    return
                }
                is StepResult.Failed -> {
                    if (result.retryable && attempt < retry.maxAttempts) {
                        pause(retry.delayFor(attempt))
                        continue
                    }
                    store.update(packId) { it.withStep(kind) { s -> s.copy(state = StepState.FAILED, error = result.message) } }
                    return
                }
            }
        }
    }
}
