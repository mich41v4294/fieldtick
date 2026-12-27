package app.fieldtick.audio.speech

import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.DoseRateUnit
import app.fieldtick.model.Trend
import java.util.Locale

/** Languages that have a phrase table. Anything else falls back to [EN]. */
enum class SpeechLanguage(val tag: String) {
    EN("en"), CS("cs"), SK("sk");

    val locale: Locale get() = Locale.forLanguageTag(tag)

    companion object {
        /** The phrase language for a BCP-47 tag or locale ("cs-CZ" → CS), or null if unsupported. */
        fun forTag(tag: String?): SpeechLanguage? {
            if (tag.isNullOrBlank()) return null
            val lang = Locale.forLanguageTag(tag).language.lowercase(Locale.ROOT)
            return entries.firstOrNull { it.tag == lang }
        }
    }
}

/**
 * Everything language-specific about speech, as data. Placeholders in templates are `{name}`;
 * the [PhraseBuilder] fills them with already-inflected noun phrases.
 */
data class PhraseTable(
    val language: SpeechLanguage,
    val numbers: NumberSpeller,
    /** Gender used for numbers in front of each unit noun. */
    val unitGender: Gender,
    /** Dose-rate unit noun phrases, keyed by unit. */
    val doseRateUnits: Map<DoseRateUnit, NounForms>,
    /** Accumulated-dose noun phrases (no "per hour"), keyed by the dose-rate unit's family. */
    val doseUnits: Map<DoseRateUnit, NounForms>,
    val cps: NounForms,
    val percent: NounForms,
    val percentGender: Gender,
    val seconds: NounForms,
    val secondsGender: Gender,
    val sigma: NounForms,
    val sigmaGender: Gender,
    /** "{n} times background". */
    val timesBackground: String,
    /** Said instead of a ratio that rounds to ≤ 1.2. */
    val atBackground: String,
    val trend: Map<Trend, String>,
    val level: Map<AlarmLevel, String>,
    val sessionDose: String,
    val doseRateAlarmDanger: String,
    val interesting: String,
    val hot: String,
    val anomaly: String,
    val rapidRise: String,
    val noData: String,
    val connectionLost: String,
    val connectionRestored: String,
    val noDetector: String,
    val watchLost: String,
    val watchGuardOff: String,
    val watchRestored: String,
    val detectorBattery: String,
    val phoneBattery: String,
    val detectorTemperature: String,
    val deviceAlarm: String,
    val backToNormal: String,
    val sessionDoseReached: String,
    val rockMeasuring: String,
    val rockSettled: String,
    val plusMinus: String,
    val findMarked: String,
    val findMarkedNumbered: String,
    /** How "1" is read as a label ("číslo jedna" in cs); null = the plain masculine numeral. */
    val labelOne: String? = null,
    val muted: String,
    val unmuted: String,
    val waitingForData: String,
)

/** The built-in phrase tables. */
object PhraseTables {

    fun forLanguage(lang: SpeechLanguage): PhraseTable = when (lang) {
        SpeechLanguage.EN -> EN
        SpeechLanguage.CS -> CS
        SpeechLanguage.SK -> SK
    }

    private fun en(singular: String, plural: String) = NounForms(singular, plural, plural, plural)

    val EN = PhraseTable(
        language = SpeechLanguage.EN,
        numbers = EnglishNumbers,
        unitGender = Gender.MASCULINE,
        doseRateUnits = mapOf(
            DoseRateUnit.MICRO_SV_H to en("micro sievert per hour", "micro sieverts per hour"),
            DoseRateUnit.NANO_SV_H to en("nano sievert per hour", "nano sieverts per hour"),
            DoseRateUnit.MICRO_R_H to en("micro roentgen per hour", "micro roentgens per hour"),
        ),
        doseUnits = mapOf(
            DoseRateUnit.MICRO_SV_H to en("micro sievert", "micro sieverts"),
            DoseRateUnit.NANO_SV_H to en("nano sievert", "nano sieverts"),
            DoseRateUnit.MICRO_R_H to en("micro roentgen", "micro roentgens"),
        ),
        cps = NounForms.invariant("C P S"),
        percent = NounForms.invariant("percent"),
        percentGender = Gender.NEUTER,
        seconds = en("second", "seconds"),
        secondsGender = Gender.FEMININE,
        sigma = NounForms.invariant("sigma"),
        sigmaGender = Gender.FEMININE,
        timesBackground = "{n} times background",
        atBackground = "background level",
        trend = mapOf(Trend.RISING to "rising", Trend.FALLING to "falling", Trend.STEADY to "steady"),
        level = mapOf(
            AlarmLevel.NONE to "", AlarmLevel.NOTICE to "Notice", AlarmLevel.WARNING to "Warning",
            AlarmLevel.DANGER to "High alarm", AlarmLevel.CONNECTION_LOST to "Warning",
        ),
        sessionDose = "session dose {dose}",
        doseRateAlarmDanger = "above your alarm level",
        interesting = "Interesting",
        hot = "Hot",
        anomaly = "Anomaly",
        rapidRise = "Rapid rise",
        noData = "No data from detector",
        connectionLost = "Detector connection lost",
        connectionRestored = "Detector connected",
        noDetector = "No detector connected",
        watchLost = "Watch not connected",
        watchGuardOff = "Watch alarms not armed. Open FieldTick on the watch",
        watchRestored = "Watch connected",
        detectorBattery = "Detector battery {pct}",
        phoneBattery = "Phone battery {pct}",
        detectorTemperature = "Detector temperature out of range",
        deviceAlarm = "Detector alarm",
        backToNormal = "Back to normal",
        sessionDoseReached = "Session dose {dose} reached",
        rockMeasuring = "Measuring, {s}",
        rockSettled = "Rock measured",
        plusMinus = "plus minus {pct}",
        findMarked = "Find marked",
        findMarkedNumbered = "Find number {n} marked",
        muted = "Sound muted",
        unmuted = "Sound on",
        waitingForData = "Waiting for data",
    )

    val CS = PhraseTable(
        language = SpeechLanguage.CS,
        numbers = CzechNumbers,
        unitGender = Gender.MASCULINE,
        doseRateUnits = mapOf(
            DoseRateUnit.MICRO_SV_H to NounForms(
                "mikrosievert za hodinu", "mikrosieverty za hodinu", "mikrosievertů za hodinu", "mikrosievertu za hodinu",
            ),
            DoseRateUnit.NANO_SV_H to NounForms(
                "nanosievert za hodinu", "nanosieverty za hodinu", "nanosievertů za hodinu", "nanosievertu za hodinu",
            ),
            DoseRateUnit.MICRO_R_H to NounForms(
                "mikrorentgen za hodinu", "mikrorentgeny za hodinu", "mikrorentgenů za hodinu", "mikrorentgenu za hodinu",
            ),
        ),
        doseUnits = mapOf(
            DoseRateUnit.MICRO_SV_H to NounForms("mikrosievert", "mikrosieverty", "mikrosievertů", "mikrosievertu"),
            DoseRateUnit.NANO_SV_H to NounForms("nanosievert", "nanosieverty", "nanosievertů", "nanosievertu"),
            DoseRateUnit.MICRO_R_H to NounForms("mikrorentgen", "mikrorentgeny", "mikrorentgenů", "mikrorentgenu"),
        ),
        cps = NounForms("impulz za sekundu", "impulzy za sekundu", "impulzů za sekundu", "impulzu za sekundu"),
        percent = NounForms("procento", "procenta", "procent", "procenta"),
        percentGender = Gender.NEUTER,
        seconds = NounForms("sekunda", "sekundy", "sekund", "sekundy"),
        secondsGender = Gender.FEMININE,
        sigma = NounForms.invariant("sigma"),
        sigmaGender = Gender.FEMININE,
        timesBackground = "{n} krát pozadí",
        atBackground = "úroveň pozadí",
        trend = mapOf(Trend.RISING to "stoupá", Trend.FALLING to "klesá", Trend.STEADY to "stabilní"),
        level = mapOf(
            AlarmLevel.NONE to "", AlarmLevel.NOTICE to "Upozornění", AlarmLevel.WARNING to "Varování",
            AlarmLevel.DANGER to "Vysoký alarm", AlarmLevel.CONNECTION_LOST to "Varování",
        ),
        sessionDose = "dávka za měření {dose}",
        doseRateAlarmDanger = "nad vaší úrovní alarmu",
        interesting = "Zajímavé",
        hot = "Horké",
        anomaly = "Anomálie",
        rapidRise = "Prudký nárůst",
        noData = "Žádná data z detektoru",
        connectionLost = "Spojení s detektorem ztraceno",
        connectionRestored = "Detektor připojen",
        noDetector = "Detektor není připojen",
        watchLost = "Hodinky nejsou připojeny",
        watchGuardOff = "Hlídání na hodinkách není zapnuté. Otevřete FieldTick na hodinkách",
        watchRestored = "Hodinky připojeny",
        detectorBattery = "Baterie detektoru {pct}",
        phoneBattery = "Baterie telefonu {pct}",
        detectorTemperature = "Teplota detektoru mimo rozsah",
        deviceAlarm = "Alarm detektoru",
        backToNormal = "Opět v normě",
        sessionDoseReached = "Dosažena dávka {dose}",
        rockMeasuring = "Měřím, {s}",
        rockSettled = "Kámen změřen",
        plusMinus = "plus minus {pct}",
        findMarked = "Nález označen",
        findMarkedNumbered = "Nález číslo {n} označen",
        labelOne = "jedna",
        muted = "Zvuk ztlumen",
        unmuted = "Zvuk zapnut",
        waitingForData = "Čekám na data",
    )

    val SK = PhraseTable(
        language = SpeechLanguage.SK,
        numbers = SlovakNumbers,
        unitGender = Gender.MASCULINE,
        doseRateUnits = mapOf(
            DoseRateUnit.MICRO_SV_H to NounForms(
                "mikrosievert za hodinu", "mikrosieverty za hodinu", "mikrosievertov za hodinu", "mikrosievertu za hodinu",
            ),
            DoseRateUnit.NANO_SV_H to NounForms(
                "nanosievert za hodinu", "nanosieverty za hodinu", "nanosievertov za hodinu", "nanosievertu za hodinu",
            ),
            DoseRateUnit.MICRO_R_H to NounForms(
                "mikroröntgen za hodinu", "mikroröntgeny za hodinu", "mikroröntgenov za hodinu", "mikroröntgenu za hodinu",
            ),
        ),
        doseUnits = mapOf(
            DoseRateUnit.MICRO_SV_H to NounForms("mikrosievert", "mikrosieverty", "mikrosievertov", "mikrosievertu"),
            DoseRateUnit.NANO_SV_H to NounForms("nanosievert", "nanosieverty", "nanosievertov", "nanosievertu"),
            DoseRateUnit.MICRO_R_H to NounForms("mikroröntgen", "mikroröntgeny", "mikroröntgenov", "mikroröntgenu"),
        ),
        cps = NounForms("impulz za sekundu", "impulzy za sekundu", "impulzov za sekundu", "impulzu za sekundu"),
        percent = NounForms("percento", "percentá", "percent", "percenta"),
        percentGender = Gender.NEUTER,
        seconds = NounForms("sekunda", "sekundy", "sekúnd", "sekundy"),
        secondsGender = Gender.FEMININE,
        sigma = NounForms.invariant("sigma"),
        sigmaGender = Gender.FEMININE,
        timesBackground = "{n} krát pozadie",
        atBackground = "úroveň pozadia",
        trend = mapOf(Trend.RISING to "stúpa", Trend.FALLING to "klesá", Trend.STEADY to "stabilné"),
        level = mapOf(
            AlarmLevel.NONE to "", AlarmLevel.NOTICE to "Upozornenie", AlarmLevel.WARNING to "Varovanie",
            AlarmLevel.DANGER to "Vysoký alarm", AlarmLevel.CONNECTION_LOST to "Varovanie",
        ),
        sessionDose = "dávka za meranie {dose}",
        doseRateAlarmDanger = "nad vašou úrovňou alarmu",
        interesting = "Zaujímavé",
        hot = "Horúce",
        anomaly = "Anomália",
        rapidRise = "Prudký nárast",
        noData = "Žiadne dáta z detektora",
        connectionLost = "Spojenie s detektorom stratené",
        connectionRestored = "Detektor pripojený",
        noDetector = "Detektor nie je pripojený",
        watchLost = "Hodinky nie sú pripojené",
        watchGuardOff = "Stráženie na hodinkách nie je zapnuté. Otvorte FieldTick na hodinkách",
        watchRestored = "Hodinky pripojené",
        detectorBattery = "Batéria detektora {pct}",
        phoneBattery = "Batéria telefónu {pct}",
        detectorTemperature = "Teplota detektora mimo rozsahu",
        deviceAlarm = "Alarm detektora",
        backToNormal = "Opäť v norme",
        sessionDoseReached = "Dosiahnutá dávka {dose}",
        rockMeasuring = "Meriam, {s}",
        rockSettled = "Kameň zmeraný",
        plusMinus = "plus mínus {pct}",
        findMarked = "Nález označený",
        findMarkedNumbered = "Nález číslo {n} označený",
        muted = "Zvuk stlmený",
        unmuted = "Zvuk zapnutý",
        waitingForData = "Čakám na dáta",
    )
}
