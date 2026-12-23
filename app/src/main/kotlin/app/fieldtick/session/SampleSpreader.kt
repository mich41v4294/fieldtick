package app.fieldtick.session

/**
 * Assigns receive times to a batch of buffered real-time records.
 *
 * The detector produces a record about every [nominalMs]; a poll can return several at once (after a
 * slow GATT round trip, a bulk spectrum read or a reconnect). Stamping them all with "now" would
 * collapse them, and [app.fieldtick.signal.SignalProcessor] drops samples whose `elapsedMs` does not
 * increase. So the batch is spread evenly backwards from now, never further back than the previous
 * batch: every returned time is strictly greater than [prevElapsedMs] and strictly increasing.
 */
object SampleSpreader {

    /** One assigned time pair. */
    data class Stamp(val elapsedMs: Long, val wallMs: Long)

    /**
     * @param n number of records in the batch (oldest first).
     * @param nowElapsed monotonic receive time of the batch.
     * @param nowWall wall-clock receive time of the batch (same instant as [nowElapsed]).
     * @param prevElapsedMs elapsed time of the last sample of the previous batch, or null.
     */
    fun spread(n: Int, nowElapsed: Long, nowWall: Long, prevElapsedMs: Long?, nominalMs: Long = 500L): List<Stamp> {
        if (n <= 0) return emptyList()
        val prev = prevElapsedMs
        val spacing: Long = when {
            prev == null -> nominalMs
            else -> ((nowElapsed - prev) / n).coerceIn(1L, nominalMs)
        }
        val out = ArrayList<Stamp>(n)
        var last = prev ?: Long.MIN_VALUE
        for (i in 0 until n) {
            var t = nowElapsed - (n - 1 - i) * spacing
            if (t <= last) t = last + 1 // degenerate: batch arrived faster than 1 ms per record
            last = t
            out += Stamp(t, nowWall - (nowElapsed - t))
        }
        return out
    }
}
