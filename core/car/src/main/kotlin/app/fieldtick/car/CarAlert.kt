package app.fieldtick.car

import app.fieldtick.audio.speech.SpeechLanguage
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * What the car core may say. Short by construction (see [CarPhrases.MAX_WORDS]): no lists, names or summaries while
 * driving. These cues are separate from the engine's dose, level and link alarms, which are never rate limited.
 */
sealed interface CarCue {
    val kind: Kind
    val priority: Priority

    enum class Kind { DRIVE_STARTED, DRIVE_STOPPED, SPOT_MARKED, SPOT_NOT_MARKED, HOTSPOT, TOO_FAST, LINK_LOST, LINK_BACK, GPS_LOST }

    /** [CONFIRMATION]: the user just asked for it, always spoken. [NORMAL], [LOW]: informational, rate limited. */
    enum class Priority { CONFIRMATION, NORMAL, LOW }

    data object DriveStarted : CarCue { override val kind = Kind.DRIVE_STARTED; override val priority = Priority.CONFIRMATION }
    data object DriveStopped : CarCue { override val kind = Kind.DRIVE_STOPPED; override val priority = Priority.CONFIRMATION }
    data object SpotMarked : CarCue { override val kind = Kind.SPOT_MARKED; override val priority = Priority.CONFIRMATION }
    data object SpotNotMarked : CarCue { override val kind = Kind.SPOT_NOT_MARKED; override val priority = Priority.CONFIRMATION }
    data class Hotspot(val doseRateMicroSvH: Double) : CarCue { override val kind = Kind.HOTSPOT; override val priority = Priority.NORMAL }
    data object TooFast : CarCue { override val kind = Kind.TOO_FAST; override val priority = Priority.LOW }
    data object LinkLost : CarCue { override val kind = Kind.LINK_LOST; override val priority = Priority.NORMAL }
    data object LinkBack : CarCue { override val kind = Kind.LINK_BACK; override val priority = Priority.LOW }
    data object GpsLost : CarCue { override val kind = Kind.GPS_LOST; override val priority = Priority.LOW }
}

/**
 * Decides whether a car cue is spoken now. Rules (docs/design/CAR_MODE.md): confirmations always (at most one per
 * second); other cues at least [Config.minGapMs] apart, at most [Config.maxPerMinute] per minute, the same kind not
 * again within its own gap, and never right after a confirmation. A cue that does not pass is dropped, not queued: a
 * late hotspot cue is worse than none. Time is passed in, so the policy is deterministic.
 */
class CarAlertPolicy(private val config: Config = Config()) {
    data class Config(
        val confirmationGapMs: Long = 1_000,
        val minGapMs: Long = 8_000,
        val maxPerMinute: Int = 6,
        val afterConfirmationMs: Long = 3_000,
        val kindGapMs: Map<CarCue.Kind, Long> = mapOf(
            CarCue.Kind.HOTSPOT to 20_000L,
            CarCue.Kind.TOO_FAST to 60_000L,
            CarCue.Kind.GPS_LOST to 60_000L,
            CarCue.Kind.LINK_LOST to 30_000L,
            CarCue.Kind.LINK_BACK to 30_000L,
        ),
    )

    private var lastConfirmationMs: Long? = null
    private var lastInfoMs: Long? = null
    private val lastByKind = HashMap<CarCue.Kind, Long>()
    private val infoTimes = ArrayDeque<Long>()

    /** True when [cue] should be spoken at [nowMs]; records it as spoken. */
    fun offer(cue: CarCue, nowMs: Long): Boolean {
        if (cue.priority == CarCue.Priority.CONFIRMATION) {
            val last = lastConfirmationMs
            if (last != null && nowMs >= last && nowMs - last < config.confirmationGapMs) return false
            lastConfirmationMs = nowMs
            return true
        }
        val conf = lastConfirmationMs
        if (conf != null && nowMs >= conf && nowMs - conf < config.afterConfirmationMs) return false
        val last = lastInfoMs
        if (last != null && nowMs >= last && nowMs - last < config.minGapMs) return false
        val sameKind = lastByKind[cue.kind]
        val kindGap = config.kindGapMs[cue.kind] ?: 0L
        if (sameKind != null && nowMs >= sameKind && nowMs - sameKind < kindGap) return false
        while (infoTimes.isNotEmpty() && nowMs - infoTimes.first() >= 60_000) infoTimes.removeFirst()
        if (infoTimes.size >= config.maxPerMinute) return false
        lastInfoMs = nowMs
        lastByKind[cue.kind] = nowMs
        infoTimes.addLast(nowMs)
        return true
    }

    fun reset() {
        lastConfirmationMs = null; lastInfoMs = null; lastByKind.clear(); infoTimes.clear()
    }
}

/** The words of the car cues in en/cs/sk. At most [MAX_WORDS] words each. */
object CarPhrases {
    const val MAX_WORDS = 5

    fun text(cue: CarCue, lang: SpeechLanguage): String = when (cue) {
        CarCue.DriveStarted -> pick(lang, "Drive started.", "Jízda zahájena.", "Jazda začatá.")
        CarCue.DriveStopped -> pick(lang, "Drive stopped.", "Jízda ukončena.", "Jazda ukončená.")
        CarCue.SpotMarked -> pick(lang, "Spot saved.", "Místo uloženo.", "Miesto uložené.")
        CarCue.SpotNotMarked -> pick(lang, "No position.", "Bez polohy.", "Bez polohy.")
        CarCue.TooFast -> pick(lang, "Too fast for spot finds.", "Příliš rychle pro hledání míst.", "Príliš rýchlo na hľadanie miest.")
        CarCue.LinkLost -> pick(lang, "Detector lost.", "Detektor odpojen.", "Detektor odpojený.")
        CarCue.LinkBack -> pick(lang, "Detector back.", "Detektor opět připojen.", "Detektor opäť pripojený.")
        CarCue.GpsLost -> pick(lang, "No GPS.", "Bez GPS.", "Bez GPS.")
        is CarCue.Hotspot -> hotspot(cue.doseRateMicroSvH, lang)
    }

    private fun pick(lang: SpeechLanguage, en: String, cs: String, sk: String) = when (lang) {
        SpeechLanguage.EN -> en
        SpeechLanguage.CS -> cs
        SpeechLanguage.SK -> sk
    }

    /** "Hotspot, 0.4 microsieverts per hour." The value is rounded to two significant-looking places. */
    internal fun hotspot(doseMicroSvH: Double, lang: SpeechLanguage): String {
        val v = if (doseMicroSvH.isFinite()) abs(doseMicroSvH) else 0.0
        val decimals = when {
            v >= 10 -> 0
            v >= 1 -> 1
            else -> 2
        }
        val factor = Math.pow(10.0, decimals.toDouble())
        val rounded = (v * factor).roundToLong() / factor
        val whole = rounded == rounded.toLong().toDouble()
        val number = if (whole) rounded.toLong().toString() else {
            String.format(Locale.ROOT, "%.${decimals}f", rounded).trimEnd('0').trimEnd('.')
        }
        val spoken = if (lang == SpeechLanguage.EN) number else number.replace('.', ',')
        return when (lang) {
            SpeechLanguage.EN -> "Hotspot, $spoken ${if (whole && rounded == 1.0) "microsievert" else "microsieverts"} per hour."
            SpeechLanguage.CS -> "Anomálie, $spoken ${unitCs(whole, rounded)} za hodinu."
            SpeechLanguage.SK -> "Anomália, $spoken ${unitSk(whole, rounded)} za hodinu."
        }
    }

    private fun unitCs(whole: Boolean, v: Double) = when {
        !whole -> "mikrosievertu"
        v == 1.0 -> "mikrosievert"
        v in 2.0..4.0 -> "mikrosiverty"
        else -> "mikrosievertů"
    }

    private fun unitSk(whole: Boolean, v: Double) = when {
        !whole -> "mikrosievertu"
        v == 1.0 -> "mikrosievert"
        v in 2.0..4.0 -> "mikrosieverty"
        else -> "mikrosievertov"
    }
}
