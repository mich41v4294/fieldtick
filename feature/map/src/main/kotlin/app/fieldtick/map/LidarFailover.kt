package app.fieldtick.map

import app.fieldtick.net.PacerPolicy
import app.fieldtick.net.RequestPacer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** A second source for a LiDAR provider, used only while (or when) the national service fails. */
data class LidarFallback(
    /** XYZ template with `{z}`, `{x}`, `{y}`. */
    val tileTemplate: String,
    val tileProvider: TileProvider,
    val attribution: Attribution,
)

/**
 * Circuit breaker for one upstream. Closed: every request goes to the primary. After [failureThreshold] consecutive
 * failures it opens and the primary is left alone for a cooldown ([baseCooldownMs], doubled by each failed probe up to
 * [maxCooldownMs]; a longer server `Retry-After` is honoured up to the same cap). When the cooldown ends exactly ONE request
 * is let through as a probe; every other request keeps using the fallback until the probe succeeds. Pure and
 * clock-injected; callers pair every [acquire] with [onSuccess] or [onFailure].
 */
class UpstreamBreaker(
    private val clock: () -> Long = System::currentTimeMillis,
    private val failureThreshold: Int = 3,
    baseCooldownMs: Long = 10 * 60_000L,
    maxCooldownMs: Long = 60 * 60_000L,
) {
    enum class Decision { PRIMARY, PROBE, FALLBACK }

    private var open = false
    private var consecutive = 0
    // The cooldown arithmetic (doubling per failed probe, longer `Retry-After` honoured, both capped) is the shared pacer's.
    private val cooldown = RequestPacer(
        PacerPolicy(minIntervalMs = 0, baseBackoffMs = baseCooldownMs, maxBackoffMs = maxCooldownMs, retryAfterCapMs = maxCooldownMs),
    )
    private var probing = false

    val isOpen: Boolean @Synchronized get() = open

    @Synchronized
    fun acquire(): Decision {
        if (!open) return Decision.PRIMARY
        if (clock() < cooldown.backoffUntilMs || probing) return Decision.FALLBACK
        probing = true
        return Decision.PROBE
    }

    @Synchronized
    fun onSuccess(decision: Decision) {
        when (decision) {
            Decision.PROBE -> reset()
            Decision.PRIMARY -> if (!open) consecutive = 0
            Decision.FALLBACK -> Unit
        }
    }

    /** [retryAfterMs] is the server's own `Retry-After`, when it sent one. */
    @Synchronized
    fun onFailure(decision: Decision, retryAfterMs: Long? = null) {
        when (decision) {
            Decision.PROBE -> {
                probing = false
                cooldown.onFailure(retryAfterMs, clock())
            }
            Decision.PRIMARY -> if (!open) {
                consecutive++
                if (consecutive >= failureThreshold) {
                    open = true
                    cooldown.onFailure(retryAfterMs, clock())
                }
            }
            Decision.FALLBACK -> Unit
        }
    }

    /** The request was cancelled before it said anything about the server: release a probe slot, change nothing else. */
    @Synchronized
    fun onAbandon(decision: Decision) {
        if (decision == Decision.PROBE) probing = false
    }

    private fun reset() {
        open = false
        probing = false
        consecutive = 0
        cooldown.onSuccess()
    }
}

/** One [UpstreamBreaker] per LiDAR provider, plus the set of providers currently served by their fallback. */
class LidarFailover(
    private val clock: () -> Long = System::currentTimeMillis,
    private val breakerFactory: () -> UpstreamBreaker = { UpstreamBreaker(clock) },
) {
    private val breakers = HashMap<String, UpstreamBreaker>()
    private val _onFallback = MutableStateFlow<Set<String>>(emptySet())

    /** Provider ids whose national source is currently considered down (UI: "national portal unavailable"). */
    val onFallback: StateFlow<Set<String>> = _onFallback.asStateFlow()

    private fun breaker(id: String) = synchronized(breakers) { breakers.getOrPut(id) { breakerFactory() } }

    fun acquire(id: String): UpstreamBreaker.Decision = breaker(id).acquire().also { publish(id) }

    fun onSuccess(id: String, decision: UpstreamBreaker.Decision) {
        breaker(id).onSuccess(decision)
        publish(id)
    }

    fun onAbandon(id: String, decision: UpstreamBreaker.Decision) = breaker(id).onAbandon(decision)

    fun onFailure(id: String, decision: UpstreamBreaker.Decision, retryAfterMs: Long? = null) {
        breaker(id).onFailure(decision, retryAfterMs)
        publish(id)
    }

    private fun publish(id: String) {
        val open = breaker(id).isOpen
        _onFallback.value = if (open) _onFallback.value + id else _onFallback.value - id
    }

    companion object {
        /** Process-wide instance used by [MapProxy] and read by the map UI. */
        val shared = LidarFailover()
    }
}
