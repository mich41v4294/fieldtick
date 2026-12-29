package app.fieldtick.audio.speech

import kotlin.math.roundToInt

/** Which way to go, relative to where the user is facing (or north-up bearings are never spoken). */
enum class GuideTurn { STRAIGHT, LEFT, RIGHT, BEHIND, UNKNOWN }

/**
 * What the sweep helper and "Navigate to" say. Kept apart from [PhraseTable] like [RockPrompts]: short plain sentences
 * with a number or two, so only the number words need inflection (cs/sk plural of metr/meter, kilometr/kilometer).
 */
sealed interface GuidanceSpeech {
    /**
     * Start walking line [ordinal] of [total]; a [ring] round a heap is a "ring". [deltaM] is how many whole metres the
     * ground is higher (positive) or lower (negative) than on the previous line, 0 when unknown or less than a metre.
     */
    data class SweepNextLine(val ordinal: Int, val total: Int, val ring: Boolean = false, val deltaM: Int = 0) : GuidanceSpeech

    /** Walked [offsetM] metres off the line; [lineOnRight] says which way to steer. */
    data class SweepOffLine(val offsetM: Int, val lineOnRight: Boolean) : GuidanceSpeech

    data object SweepBackOnLine : GuidanceSpeech
    data object SweepAllDone : GuidanceSpeech

    /** Navigate to: [distanceM] to the target, [turn] relative to the user's heading. */
    data class NavDistance(val distanceM: Int, val turn: GuideTurn) : GuidanceSpeech

    data object NavArrived : GuidanceSpeech

    /** Peak locator: the estimated peak is about [distanceM] metres away, [turn] relative to the user's heading. */
    data class PeakLocated(val distanceM: Int, val turn: GuideTurn) : GuidanceSpeech

    /** A short sentence another feature built per language (the car-mode voice cues): [textFor] returns the words. */
    class Phrase(val textFor: (SpeechLanguage) -> String) : GuidanceSpeech
}

object GuidancePhrases {
    fun text(s: GuidanceSpeech, lang: SpeechLanguage): String = when (s) {
        is GuidanceSpeech.SweepNextLine -> {
            val noun = when (lang) {
                SpeechLanguage.EN -> if (s.ring) "Ring" else "Line"
                SpeechLanguage.CS -> if (s.ring) "Okruh" else "Linie"
                SpeechLanguage.SK -> if (s.ring) "Okruh" else "Línia"
            }
            val of = if (lang == SpeechLanguage.EN) "of" else "z"
            "$noun ${s.ordinal} $of ${s.total}${heightChange(s.deltaM, lang)}."
        }
        is GuidanceSpeech.SweepOffLine -> when (lang) {
            SpeechLanguage.EN -> "Off the line, ${metres(s.offsetM, lang)}. The line is on your ${if (s.lineOnRight) "right" else "left"}."
            SpeechLanguage.CS -> "Mimo linii, ${metres(s.offsetM, lang)}. Linie je ${if (s.lineOnRight) "vpravo" else "vlevo"}."
            SpeechLanguage.SK -> "Mimo línie, ${metres(s.offsetM, lang)}. Línia je ${if (s.lineOnRight) "vpravo" else "vľavo"}."
        }
        GuidanceSpeech.SweepBackOnLine -> when (lang) {
            SpeechLanguage.EN -> "Back on the line."
            SpeechLanguage.CS -> "Zpět na linii."
            SpeechLanguage.SK -> "Späť na línii."
        }
        GuidanceSpeech.SweepAllDone -> when (lang) {
            SpeechLanguage.EN -> "All lines done."
            SpeechLanguage.CS -> "Všechny linie hotové."
            SpeechLanguage.SK -> "Všetky línie hotové."
        }
        is GuidanceSpeech.NavDistance -> "${distance(s.distanceM, lang)}${turn(s.turn, lang)}"
        is GuidanceSpeech.Phrase -> s.textFor(lang)
        is GuidanceSpeech.PeakLocated -> peak(s, lang)
        GuidanceSpeech.NavArrived -> when (lang) {
            SpeechLanguage.EN -> "You have arrived."
            SpeechLanguage.CS -> "Jste na místě."
            SpeechLanguage.SK -> "Ste na mieste."
        }
    }

    private fun peak(s: GuidanceSpeech.PeakLocated, lang: SpeechLanguage): String {
        val d = metres(s.distanceM.coerceAtLeast(1), lang)
        return when (lang) {
            SpeechLanguage.EN -> "Peak about $d " + when (s.turn) {
                GuideTurn.STRAIGHT -> "ahead."; GuideTurn.LEFT -> "to your left."; GuideTurn.RIGHT -> "to your right."
                GuideTurn.BEHIND -> "behind you."; GuideTurn.UNKNOWN -> "away."
            }
            SpeechLanguage.CS -> "Vrchol asi $d " + when (s.turn) {
                GuideTurn.STRAIGHT -> "před vámi."; GuideTurn.LEFT -> "vlevo."; GuideTurn.RIGHT -> "vpravo."
                GuideTurn.BEHIND -> "za vámi."; GuideTurn.UNKNOWN -> "daleko."
            }
            SpeechLanguage.SK -> "Vrchol približne $d " + when (s.turn) {
                GuideTurn.STRAIGHT -> "pred vami."; GuideTurn.LEFT -> "vľavo."; GuideTurn.RIGHT -> "vpravo."
                GuideTurn.BEHIND -> "za vami."; GuideTurn.UNKNOWN -> "ďaleko."
            }
        }
    }

    /** ", about 2 metres higher" (empty for 0). */
    private fun heightChange(deltaM: Int, lang: SpeechLanguage): String {
        if (deltaM == 0) return ""
        val n = kotlin.math.abs(deltaM)
        val up = deltaM > 0
        return when (lang) {
            SpeechLanguage.EN -> ", about ${metres(n, lang)} ${if (up) "higher" else "lower"}"
            SpeechLanguage.CS -> ", asi o ${metres(n, lang)} ${if (up) "výše" else "níže"}"
            SpeechLanguage.SK -> ", približne o ${metres(n, lang)} ${if (up) "vyššie" else "nižšie"}"
        }
    }

    private fun turn(t: GuideTurn, lang: SpeechLanguage): String = when (t) {
        GuideTurn.UNKNOWN -> "."
        GuideTurn.STRAIGHT -> when (lang) { SpeechLanguage.EN -> ", straight ahead."; SpeechLanguage.CS -> ", rovně."; SpeechLanguage.SK -> ", rovno." }
        GuideTurn.LEFT -> when (lang) { SpeechLanguage.EN -> ", to the left."; SpeechLanguage.CS -> ", vlevo."; SpeechLanguage.SK -> ", vľavo." }
        GuideTurn.RIGHT -> when (lang) { SpeechLanguage.EN -> ", to the right."; SpeechLanguage.CS -> ", vpravo."; SpeechLanguage.SK -> ", vpravo." }
        GuideTurn.BEHIND -> when (lang) { SpeechLanguage.EN -> ", behind you."; SpeechLanguage.CS -> ", za vámi."; SpeechLanguage.SK -> ", za vami." }
    }

    /** A distance in whole metres up to 950 m, in half kilometres above. */
    internal fun distance(m: Int, lang: SpeechLanguage): String {
        if (m < 1000) return metres(m, lang)
        val halfKm = (m / 500.0).roundToInt() // in units of 500 m
        val whole = halfKm / 2
        val half = halfKm % 2 == 1
        return if (!half) kilometres(whole, lang) else when (lang) {
            SpeechLanguage.EN -> "$whole.5 kilometres"
            SpeechLanguage.CS -> "$whole,5 kilometru"
            SpeechLanguage.SK -> "$whole,5 kilometra"
        }
    }

    internal fun metres(m: Int, lang: SpeechLanguage): String = when (lang) {
        SpeechLanguage.EN -> if (m == 1) "1 metre" else "$m metres"
        SpeechLanguage.CS -> "$m ${plural(m, "metr", "metry", "metrů")}"
        SpeechLanguage.SK -> "$m ${plural(m, "meter", "metre", "metrov")}"
    }

    private fun kilometres(k: Int, lang: SpeechLanguage): String = when (lang) {
        SpeechLanguage.EN -> if (k == 1) "1 kilometre" else "$k kilometres"
        SpeechLanguage.CS -> "$k ${plural(k, "kilometr", "kilometry", "kilometrů")}"
        SpeechLanguage.SK -> "$k ${plural(k, "kilometer", "kilometre", "kilometrov")}"
    }

    private fun plural(n: Int, one: String, few: String, many: String): String = when {
        n == 1 -> one
        n in 2..4 -> few
        else -> many
    }
}
