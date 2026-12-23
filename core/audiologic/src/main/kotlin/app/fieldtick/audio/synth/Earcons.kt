package app.fieldtick.audio.synth

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

/**
 * Short sound signals ("earcons") that must be recognisable without looking at anything.
 *
 * Each one differs from the others in **rhythm** (number and spacing of notes) *and* **pitch
 * contour** (rising, falling, alternating or flat), not only in pitch, so they stay distinct
 * through earbuds, wind noise and imperfect hearing. They are built from soft sine-based tones
 * with smooth envelopes: attention-getting, never harsh.
 *
 * [priority] orders preemption: a higher-priority earcon cuts a lower one short.
 */
enum class Earcon(val priority: Int) {
    /** Level 1 alarm: two gentle rising notes ("ding-dong" upwards). */
    NOTICE(3),
    /** Level 2 alarm: rising three-note figure, played twice. */
    WARNING(4),
    /** Level 3 alarm: fast high/low alternation, four pairs, the only "siren-like" contour. */
    DANGER(6),
    /** Detector link lost: two slow falling glides. */
    CONNECTION_LOST(5),
    /** Detector link back: one quick rising glide and a short ping. */
    CONNECTION_RESTORED(2),
    /** Alarm cleared: a falling major third, soft (resolution). */
    BACK_TO_NORMAL(2),
    /** Significance hotspot: quick four-note rising arpeggio. */
    HOTSPOT(4),
    /** Find marked: two identical high pings (camera-like). */
    FIND_MARKED(1),
    /** Rock measurement settled: "ta-ta-taaa", the last note a fifth higher. */
    ROCK_SETTLED(1),
    /** Ticks muted: one short falling blip. */
    MUTED(1),
    /** Ticks unmuted: one short rising blip. */
    UNMUTED(1),
}

/** A single note of an earcon. Frequencies glide exponentially from [f0] to [f1]. */
data class EarconNote(
    val startMs: Int,
    val durMs: Int,
    val f0: Double,
    val f1: Double = f0,
    val amp: Double = 0.8,
    /** Relative 2nd/3rd harmonic content, 0 = pure sine. */
    val brightness: Double = 0.25,
)

/** Note scores and a renderer for every [Earcon]. Pure Kotlin; thread-safe (stateless). */
object EarconLibrary {

    private val C5 = 523.25
    private val E5 = 659.25
    private val G5 = 783.99
    private val A5 = 880.0
    private val C6 = 1046.5
    private val E6 = 1318.5
    private val G6 = 1568.0

    /** The note score for [e]. */
    fun score(e: Earcon): List<EarconNote> = when (e) {
        Earcon.NOTICE -> listOf(
            EarconNote(0, 140, G5, amp = 0.7),
            EarconNote(170, 220, C6, amp = 0.7),
        )
        Earcon.WARNING -> buildList {
            for (rep in 0..1) {
                val t = rep * 420
                add(EarconNote(t, 90, A5, amp = 0.8, brightness = 0.35))
                add(EarconNote(t + 110, 90, 1174.7, amp = 0.8, brightness = 0.35))
                add(EarconNote(t + 220, 150, 1480.0, amp = 0.8, brightness = 0.35))
            }
        }
        Earcon.DANGER -> buildList {
            for (pair in 0 until 4) {
                val t = pair * 260
                add(EarconNote(t, 110, 1400.0, amp = 0.95, brightness = 0.45))
                add(EarconNote(t + 130, 110, 990.0, amp = 0.95, brightness = 0.45))
            }
        }
        Earcon.CONNECTION_LOST -> listOf(
            EarconNote(0, 380, 900.0, 350.0, amp = 0.8),
            EarconNote(480, 380, 900.0, 350.0, amp = 0.8),
        )
        Earcon.CONNECTION_RESTORED -> listOf(
            EarconNote(0, 200, 350.0, 900.0, amp = 0.7),
            EarconNote(240, 90, C6, amp = 0.6),
        )
        Earcon.BACK_TO_NORMAL -> listOf(
            EarconNote(0, 160, E5, amp = 0.55, brightness = 0.1),
            EarconNote(190, 260, C5, amp = 0.55, brightness = 0.1),
        )
        Earcon.HOTSPOT -> listOf(
            EarconNote(0, 60, C5, amp = 0.7),
            EarconNote(70, 60, E5, amp = 0.7),
            EarconNote(140, 60, G5, amp = 0.7),
            EarconNote(210, 140, C6, amp = 0.75),
        )
        Earcon.FIND_MARKED -> listOf(
            EarconNote(0, 70, E6, amp = 0.55, brightness = 0.1),
            EarconNote(130, 70, E6, amp = 0.55, brightness = 0.1),
        )
        Earcon.ROCK_SETTLED -> listOf(
            EarconNote(0, 80, C6, amp = 0.6),
            EarconNote(120, 80, C6, amp = 0.6),
            EarconNote(240, 260, G6, amp = 0.6),
        )
        Earcon.MUTED -> listOf(EarconNote(0, 110, 700.0, 420.0, amp = 0.55, brightness = 0.1))
        Earcon.UNMUTED -> listOf(EarconNote(0, 110, 420.0, 700.0, amp = 0.55, brightness = 0.1))
    }

    /** Total duration of [e] in milliseconds. */
    fun durationMs(e: Earcon): Int = score(e).maxOf { it.startMs + it.durMs }

    /** Renders [e] as mono float PCM in [-1, 1] at [sampleRate]. */
    fun render(e: Earcon, sampleRate: Int): FloatArray {
        val notes = score(e)
        val total = (durationMs(e).toLong() * sampleRate / 1000).toInt() + 1
        val out = FloatArray(total)
        for (n in notes) renderNote(n, sampleRate, out)
        for (i in out.indices) out[i] = SoftLimiter.apply(out[i])
        return out
    }

    private fun renderNote(n: EarconNote, sr: Int, out: FloatArray) {
        val start = (n.startMs.toLong() * sr / 1000).toInt()
        val len = (n.durMs.toLong() * sr / 1000).toInt()
        val attack = minOf(len / 3, (0.008 * sr).toInt()).coerceAtLeast(1)
        val release = minOf(len / 2, (0.040 * sr).toInt()).coerceAtLeast(1)
        val norm = 1.0 + n.brightness * (0.5 + 0.25)
        var phase = 0.0
        for (j in 0 until len) {
            val idx = start + j
            if (idx >= out.size) break
            val t = j.toDouble() / len
            val f = n.f0 * (n.f1 / n.f0).pow(t)
            phase += 2 * PI * f / sr
            val env = when {
                j < attack -> 0.5 - 0.5 * cos(PI * j / attack)
                j >= len - release -> 0.5 - 0.5 * cos(PI * (len - j) / release)
                else -> 1.0
            }
            val s = sin(phase) + n.brightness * (0.5 * sin(2 * phase) + 0.25 * sin(3 * phase))
            out[idx] += (n.amp * env * s / norm).toFloat()
        }
    }
}
