package app.fieldtick.audiopulse

import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Detects and suppresses **our own tick sounds** coming back into the input.
 *
 * FieldTick plays a tick per count. If the phone speaker plays it and the microphone hears it, or a
 * TRRS adapter couples the headphone line into the mic line, each tick is counted again, which plays
 * another tick: a positive feedback loop that inflates the rate (to 1/(1 − g) of the truth for a loop
 * gain g < 1, without bound for g ≥ 1). Our ticks are short clicks just like a Geiger's, so they
 * cannot be told apart by shape.
 *
 * They can be told apart by **timing**: the audio engine knows when it plays each tick ([onOwnTick],
 * in capture frames). A tick that comes back arrives a fixed route latency L later (output buffer +
 * air/cable + input buffer, typically 20–300 ms). The guard histograms the lag from every recent tick
 * to every detected pulse; independent pulses spread evenly, echoes pile up in one bin. Once a bin
 * stands out ([suspected]), pulses that start within ±[jitterMs] of `tick + L` are rejected
 * ([RejectReason.OWN_TICK]) and that time is taken out of the live time, so the rate stays unbiased.
 *
 * The real fix is not to create the loop (ticks muted or on earbuds in acoustic mode); the app
 * enforces that ([FeedbackRules]). The guard is the safety net, e.g. for crosstalk in TRRS adapters.
 */
class FeedbackGuard(
    private val sampleRate: Int,
    private val maxLagMs: Int = 400,
    private val binMs: Double = 1.0,
    private val jitterMs: Double = 3.0,
) {
    private val bins = (maxLagMs / binMs).roundToInt()
    private val hist = DoubleArray(bins)
    private val framesPerBin = binMs * sampleRate / 1000
    private val maxLagFrames = (maxLagMs.toLong() * sampleRate) / 1000
    private val jitterFrames = (jitterMs * sampleRate / 1000).toLong()

    private val ticks = LongArray(1024)
    private var tickHead = 0
    private var tickCount = 0
    private var pulsesSeen = 0L
    private var lastDecayFrame = 0L

    /** Learned route latency, frames; −1 while no feedback is seen. */
    var lagFrames: Long = -1
        private set

    /** True when our own ticks are being counted (the warning shown in the UI). */
    val suspected: Boolean get() = lagFrames >= 0

    val lagMs: Double get() = if (lagFrames < 0) Double.NaN else lagFrames * 1000.0 / sampleRate

    /** A tick we played (or scheduled), mapped to the capture timeline. Any order; kept sorted. */
    fun onOwnTick(frame: Long) {
        if (tickCount == ticks.size) { tickHead = (tickHead + 1) % ticks.size; tickCount-- }
        var k = tickCount
        while (k > 0 && ticks[(tickHead + k - 1) % ticks.size] > frame) {
            ticks[(tickHead + k) % ticks.size] = ticks[(tickHead + k - 1) % ticks.size]
            k--
        }
        ticks[(tickHead + k) % ticks.size] = frame
        tickCount++
    }

    /** True if a pulse starting at [frame] is the echo of a tick (only once feedback is established). */
    fun isEcho(frame: Long): Boolean {
        if (lagFrames < 0) return false
        for (k in tickCount - 1 downTo 0) {
            val t = ticks[(tickHead + k) % ticks.size]
            val d = frame - (t + lagFrames)
            if (d > jitterFrames) break // older ticks are even further away
            if (d >= -jitterFrames) return true
        }
        return false
    }

    /** Every detected pulse (echo or not) feeds the lag statistics. */
    fun observe(frame: Long) {
        pulsesSeen++
        for (k in tickCount - 1 downTo 0) {
            val t = ticks[(tickHead + k) % ticks.size]
            val lag = frame - t
            if (lag > maxLagFrames) break
            if (lag >= 0) hist[(lag / framesPerBin).toInt().coerceAtMost(bins - 1)] += 1.0
        }
    }

    /** Re-evaluates the statistics; call about once per reading interval. */
    fun evaluate(nowFrame: Long) {
        // Forget slowly (half-life ≈ 30 s) so a route change is relearned.
        if (nowFrame - lastDecayFrame > sampleRate * 30L) {
            for (i in hist.indices) hist[i] *= 0.5
            lastDecayFrame = nowFrame
        }
        var total = 0.0
        for (v in hist) total += v
        val group = max(1, (jitterMs / binMs).roundToInt())
        if (total < MIN_PAIRS) { if (total < 1) lagFrames = -1; return }
        var best = 0.0
        var bestI = -1
        for (i in 0..bins - group) {
            var s = 0.0
            for (j in i until i + group) s += hist[j]
            if (s > best) { best = s; bestI = i }
        }
        val expected = total * group / bins
        val z = (best - expected) / sqrt(expected + 1.0)
        if (bestI >= 0 && best >= 4 * expected && z >= Z_DETECT) {
            var wsum = 0.0
            var w = 0.0
            for (j in bestI until bestI + group) { wsum += hist[j] * (j + 0.5); w += hist[j] }
            lagFrames = (wsum / w * framesPerBin).toLong()
        } else if (z < Z_DETECT / 2) {
            lagFrames = -1
        }
    }

    /** Frames of [from, to) blanked around tick echoes (taken out of the live time). */
    fun blankedFrames(from: Long, to: Long): Long {
        if (lagFrames < 0) return 0
        var sum = 0L
        var coveredTo = from
        for (k in 0 until tickCount) {
            val c = ticks[(tickHead + k) % ticks.size] + lagFrames
            val a = max(c - jitterFrames, coveredTo)
            val b = minOf(c + jitterFrames, to)
            if (b > a) { sum += b - a; coveredTo = b }
        }
        return sum
    }

    fun reset() {
        hist.fill(0.0); tickCount = 0; tickHead = 0; lagFrames = -1; pulsesSeen = 0
    }

    companion object {
        const val MIN_PAIRS = 20.0
        const val Z_DETECT = 6.0
    }
}

/** Where FieldTick's own ticks currently play. */
enum class TickOutputRoute {
    /** Ticks are off or muted. */
    NONE,
    /** Phone loudspeaker (or the earpiece). */
    PHONE_SPEAKER,
    /** Wired headphones on the same adapter/jack as the audio input (TRRS crosstalk possible). */
    WIRED_SAME_ADAPTER,
    /** Bluetooth earbuds, a watch, or another device. */
    OTHER_DEVICE,
}

/** What to do about ticks while the audio input is counting. */
enum class FeedbackAction {
    /** No risk. */
    OK,
    /** Mute ticks while counting (they would be heard by the microphone). */
    MUTE_TICKS,
    /** Allowed, but warn and rely on the [FeedbackGuard] (electrical crosstalk is possible). */
    WARN,
}

/** The app's policy for ticks vs. audio input; pure so the UI and the service agree. */
object FeedbackRules {
    fun decide(mode: InputMode, route: TickOutputRoute, inputIsBuiltInMic: Boolean): FeedbackAction = when {
        route == TickOutputRoute.NONE || route == TickOutputRoute.OTHER_DEVICE -> FeedbackAction.OK
        route == TickOutputRoute.PHONE_SPEAKER && (mode == InputMode.ACOUSTIC || inputIsBuiltInMic) -> FeedbackAction.MUTE_TICKS
        route == TickOutputRoute.PHONE_SPEAKER -> FeedbackAction.OK
        else -> FeedbackAction.WARN
    }
}
