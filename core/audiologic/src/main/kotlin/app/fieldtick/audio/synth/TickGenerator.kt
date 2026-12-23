package app.fieldtick.audio.synth

import kotlin.math.ln
import kotlin.random.Random

/**
 * Decides *when* Geiger ticks happen, in absolute sample positions.
 *
 * The RadiaCode doesn't stream individual pulses, so tick times are synthesised:
 *
 * - **Exact-count mode** ([onCounts]): the detector reported `N` counts over the last interval.
 *   After the divider, `N / divider` ticks (the remainder is carried to the next batch, so no
 *   count is ever lost) are placed at uniformly random times within the **next** interval of
 *   the same length. Uniform placement of a known count is exactly what a Poisson process looks
 *   like conditioned on that count, so it sounds natural and is count-exact. The cost is one
 *   interval of latency (about 500 ms at 2 Hz polling).
 * - **Rate mode** ([onRate]): no counts available, so ticks follow a Poisson process at the
 *   (divided) rate, using exponential inter-arrival times. The process is memoryless, so the
 *   next arrival is simply re-drawn whenever the rate changes.
 *
 * Only one source is active at a time: an [onCounts] call switches off the Poisson process and
 * an [onRate] call drops the pending exact-count ticks.
 *
 * **Staleness:** if no update arrives for [staleSamples], rate mode stops ticking. A dead link
 * must sound dead, never like "still background". Exact-count ticks end by themselves once
 * their interval has been played.
 *
 * Not thread-safe; owned by the render thread.
 */
class TickGenerator(
    private val sampleRate: Int,
    private val random: Random,
    val divider: TickDivider = TickDivider(),
    private val staleSamples: Long = sampleRate * 2L,
) {
    private var queue = LongArray(64)
    private var head = 0
    private var tail = 0
    private var carry = 0L
    private var poissonRateTps = 0.0 // divided ticks per second, rate mode only
    private var nextPoisson = Long.MAX_VALUE
    private var lastUpdate = Long.MIN_VALUE / 2

    /** Total ticks emitted since construction (for diagnostics and tests). */
    var ticksEmitted: Long = 0
        private set

    /** Ticks currently waiting in the exact-count queue. */
    val pendingTicks: Int get() = tail - head

    /**
     * Exact-count update.
     * @param now current sample position (start of the next block to render).
     * @param counts counts observed by the detector over the last interval.
     * @param intervalSamples length of that interval in samples; ticks are spread over
     *   `[now, now + intervalSamples)`.
     */
    fun onCounts(now: Long, counts: Long, intervalSamples: Long) {
        lastUpdate = now
        poissonRateTps = 0.0
        nextPoisson = Long.MAX_VALUE
        if (counts < 0 || intervalSamples <= 0) return
        val rateCps = counts * sampleRate.toDouble() / intervalSamples
        val div = divider.update(rateCps, now * 1000 / sampleRate)
        carry += counts
        val ticks = (carry / div).toInt().coerceAtMost(MAX_TICKS_PER_BATCH)
        carry -= ticks.toLong() * div
        // If even the cap couldn't absorb the counts (absurd rates), forget the excess.
        if (carry >= div) carry %= div
        if (ticks == 0) return
        ensureCapacity(ticks)
        for (i in 0 until ticks) {
            queue[tail++] = now + (random.nextDouble() * intervalSamples).toLong()
        }
        queue.sort(head, tail)
    }

    /**
     * Rate update (fallback when counts aren't available).
     * @param rateCps undivided counts per second; <= 0 silences.
     */
    fun onRate(now: Long, rateCps: Double) {
        lastUpdate = now
        head = 0; tail = 0; carry = 0
        val r = if (rateCps.isFinite() && rateCps > 0) rateCps else 0.0
        val div = divider.update(r, now * 1000 / sampleRate)
        poissonRateTps = r / div
        nextPoisson = if (poissonRateTps > 0) now + expSamples(poissonRateTps) else Long.MAX_VALUE
    }

    /** Drops every scheduled tick and the Poisson process (mode change, reset). */
    fun clear() {
        head = 0; tail = 0; carry = 0
        poissonRateTps = 0.0
        nextPoisson = Long.MAX_VALUE
        divider.reset()
    }

    /**
     * Writes the absolute sample position of every tick that starts in `[blockStart, blockEnd)`
     * into [out] (at most `out.size`; any excess is postponed to the next block, never lost).
     * @return the number of positions written.
     */
    fun collect(blockStart: Long, blockEnd: Long, out: LongArray): Int {
        var n = 0
        if (blockStart - lastUpdate > staleSamples) {
            poissonRateTps = 0.0
            nextPoisson = Long.MAX_VALUE
        }
        while (head < tail && queue[head] < blockEnd && n < out.size) {
            out[n++] = maxOf(queue[head++], blockStart)
            ticksEmitted++
        }
        if (head == tail) { head = 0; tail = 0 }
        while (nextPoisson < blockEnd && n < out.size) {
            out[n++] = maxOf(nextPoisson, blockStart)
            ticksEmitted++
            nextPoisson = if (poissonRateTps > 0) nextPoisson + expSamples(poissonRateTps) else Long.MAX_VALUE
        }
        return n
    }

    private fun expSamples(ratePerS: Double): Long {
        val u = 1.0 - random.nextDouble() // (0, 1]
        return maxOf(1L, (-ln(u) / ratePerS * sampleRate).toLong())
    }

    private fun ensureCapacity(extra: Int) {
        if (head > 0) {
            queue.copyInto(queue, 0, head, tail)
            tail -= head; head = 0
        }
        if (tail + extra > queue.size) {
            var size = queue.size
            while (tail + extra > size) size *= 2
            queue = queue.copyOf(size)
        }
    }

    companion object {
        /** Safety cap on ticks per batch; the divider keeps real batches far below this. */
        const val MAX_TICKS_PER_BATCH = 512
    }
}
