package app.fieldtick.fuzz

import java.io.ByteArrayInputStream
import java.io.InputStream

/**
 * Shared harness for the fuzz targets. A target passes when the parser either returns normally or throws one of
 * the failure types its contract names (typed, catchable by the app). Anything else (IndexOutOfBounds, NPE,
 * NumberFormat, OutOfMemory, StackOverflow, ...) escapes this helper and is reported as a finding; so is an input
 * that takes longer than [SLOW_MS] (a hang or quadratic blow-up shows up as a timeout instead of a crash).
 */
internal object Fz {
    const val SLOW_MS = 15_000L

    inline fun <T> run(vararg allowed: Class<out Throwable>, block: () -> T): T? {
        val start = System.nanoTime()
        var result: T? = null
        try {
            result = block()
        } catch (e: Throwable) {
            // NumberFormatException is an IllegalArgumentException, which several contracts allow; a number the parser
            // did not guard is still a defect, so it is never accepted as a typed failure.
            if (e is NumberFormatException || allowed.none { it.isInstance(e) }) throw e
        }
        val ms = (System.nanoTime() - start) / 1_000_000
        if (ms > SLOW_MS) throw AssertionError("Input took $ms ms (limit $SLOW_MS ms)")
        return result
    }

    fun stream(data: ByteArray): InputStream = ByteArrayInputStream(data)
}
