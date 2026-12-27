package app.fieldtick.model.coverage

import kotlin.math.abs
import kotlin.math.roundToInt

/** What "Navigate to" decides to say, in numbers (the words come from the audio layer's phrase tables). */
sealed interface NavSpeech {
    /** [distanceM] already rounded to a speakable value; [turn] relative to the heading, null without a heading. */
    data class Distance(val distanceM: Int, val turn: NavTurn?) : NavSpeech
    data object Arrived : NavSpeech
}

enum class NavTurn { STRAIGHT, LEFT, RIGHT, BEHIND;
    companion object {
        /** Same bands as the on-screen card: within 15 degrees straight, beyond 165 behind. */
        fun of(relativeDeg: Double): NavTurn = when {
            abs(relativeDeg) <= 15 -> STRAIGHT
            abs(relativeDeg) >= 165 -> BEHIND
            relativeDeg > 0 -> RIGHT
            else -> LEFT
        }
    }
}

/**
 * Decides when optional spoken guidance should speak, so it helps and does not chatter: at the start, when the distance
 * has dropped to 60 % of the last announced one, when the direction band changed (at most every 8 s), every 45 s while
 * moving, and once on arrival. Pure: feed it the clock.
 */
class NavAudioGuide(
    private val minGapMs: Long = 8_000,
    private val reminderMs: Long = 45_000,
) {
    private var lastAt: Long? = null
    private var lastDistance = Double.NaN
    private var lastTurn: NavTurn? = null
    private var arrivedSpoken = false

    fun reset() {
        lastAt = null; lastDistance = Double.NaN; lastTurn = null; arrivedSpoken = false
    }

    fun update(nowMs: Long, distanceM: Double, relativeDeg: Double?, arrived: Boolean): NavSpeech? {
        if (!distanceM.isFinite()) return null
        if (arrived) {
            if (arrivedSpoken) return null
            arrivedSpoken = true
            lastAt = nowMs
            return NavSpeech.Arrived
        }
        if (arrivedSpoken) {
            // Left the spot again: guide as if it were a fresh start.
            arrivedSpoken = false
            lastAt = null
        }
        val turn = relativeDeg?.let(NavTurn::of)
        val at = lastAt
        val due = when {
            at == null -> true
            nowMs - at < minGapMs -> false
            distanceM <= lastDistance * 0.6 -> true
            turn != null && turn != lastTurn -> true
            nowMs - at >= reminderMs && abs(distanceM - lastDistance) >= 5.0 -> true
            else -> false
        }
        if (!due) return null
        lastAt = nowMs
        lastDistance = distanceM
        lastTurn = turn
        return NavSpeech.Distance(speakable(distanceM), turn)
    }

    companion object {
        /** Rounds to what people say: 5 m steps below 50 m, 10 m below 200 m, 50 m below 1 km, 100 m above. */
        fun speakable(distanceM: Double): Int = when {
            distanceM < 50 -> ((distanceM / 5).roundToInt() * 5).coerceAtLeast(5)
            distanceM < 200 -> (distanceM / 10).roundToInt() * 10
            distanceM < 1000 -> (distanceM / 50).roundToInt() * 50
            else -> (distanceM / 100).roundToInt() * 100
        }
    }
}
