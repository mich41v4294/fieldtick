package app.fieldtick.audio.speech

import app.fieldtick.audio.AlertKind
import app.fieldtick.audio.AudioAlert
import app.fieldtick.audio.SpokenReading
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.AnnounceItem
import app.fieldtick.model.DoseRateUnit
import java.util.Locale

/**
 * Builds short, number-first spoken phrases from a [PhraseTable].
 *
 * Numbers are spelled out as words, so pronunciation doesn't depend on how a TTS engine
 * happens to read "0.25" or "0,25". Values are rounded to two significant digits, which is
 * as much as a listener on the move can take in. Czech and Slovak nouns are inflected for
 * 1 / 2–4 / 5+ / decimal.
 *
 * Example output:
 * - en: "zero point two five micro sieverts per hour, three times background, rising"
 * - cs: "nula celá dvacet pět mikrosievertu za hodinu, tři krát pozadí, stoupá"
 * - sk: "dve celé päť mikrosievertu za hodinu, desať krát pozadie, klesá"
 *
 * Stateless apart from its configuration; thread-safe.
 *
 * @param table the language data; use the table for the language the TTS voice actually
 *   speaks (see `Announcer.resolvedLanguage`), never Czech words for an English voice.
 * @param unit the dose-rate unit to speak.
 */
class PhraseBuilder(
    val table: PhraseTable,
    val unit: DoseRateUnit = DoseRateUnit.MICRO_SV_H,
) {
    constructor(language: SpeechLanguage, unit: DoseRateUnit = DoseRateUnit.MICRO_SV_H) :
        this(PhraseTables.forLanguage(language), unit)

    private val nums = table.numbers

    private fun qty(n: SpokenNumber, forms: NounForms, gender: Gender) =
        nums.number(n, gender) + " " + forms.forNumber(n)

    /** "zero point two five micro sieverts per hour" (in [unit]). */
    fun doseRate(microSvH: Double): String =
        qty(SpokenNumber.of(unit.fromMicroSvH(microSvH)), table.doseRateUnits.getValue(unit), table.unitGender)

    /** "one point two micro sieverts" (accumulated dose, in [unit]'s family). */
    fun dose(microSv: Double): String =
        qty(SpokenNumber.of(unit.fromMicroSvH(microSv)), table.doseUnits.getValue(unit), table.unitGender)

    /** "forty C P S". */
    fun cps(cps: Double): String = qty(SpokenNumber.of(cps), table.cps, table.unitGender)

    /** "three times background", or "background level" when the ratio rounds to ≤ 1.2. */
    fun ratio(ratio: Double): String {
        val n = SpokenNumber.of(ratio)
        if (n.toString().toDouble() <= 1.2) return table.atBackground
        return table.timesBackground.replace("{n}", nums.number(n, Gender.MASCULINE))
    }

    /** "twenty percent" (integer). */
    fun percent(pct: Double): String = qty(SpokenNumber.integer(pct), table.percent, table.percentGender)

    private fun relError(pct: Double): String {
        val n = if (pct >= 10) SpokenNumber.integer(pct) else SpokenNumber.of(pct)
        return table.plusMinus.replace("{pct}", qty(n, table.percent, table.percentGender))
    }

    /**
     * A periodic or on-demand reading with the selected [items], in a fixed order:
     * dose rate, cps, × background, trend, session dose. Missing values are skipped; if
     * nothing is left, says "waiting for data".
     */
    fun reading(r: SpokenReading, items: Set<AnnounceItem>): String {
        val parts = buildList {
            if (AnnounceItem.DOSE_RATE in items) r.doseRateMicroSvH?.let { add(doseRate(it)) }
            if (AnnounceItem.CPS in items) r.cps?.let { add(cps(it)) }
            if (AnnounceItem.BACKGROUND_RATIO in items) r.backgroundRatio?.let { add(ratio(it)) }
            if (AnnounceItem.TREND in items) r.trend?.let { add(table.trend.getValue(it)) }
            if (AnnounceItem.SESSION_DOSE in items) r.sessionDoseMicroSv?.let {
                add(table.sessionDose.replace("{dose}", dose(it)))
            }
        }
        return sentence(if (parts.isEmpty()) listOf(table.waitingForData) else parts)
    }

    /** The phrase for an alert. Short; the earcon before it already conveys the severity. */
    fun alert(a: AudioAlert): String {
        val parts: List<String> = when (a.kind) {
            AlertKind.DOSE_RATE -> buildList {
                add(levelWord(a.level))
                a.doseRateMicroSvH?.let { add(doseRate(it)) }
                if (a.level == AlarmLevel.DANGER) add(table.doseRateAlarmDanger)
            }
            AlertKind.RELATIVE -> buildList {
                add(if (a.level >= AlarmLevel.WARNING) table.hot else table.interesting)
                a.backgroundRatio?.let { add(ratio(it)) }
            }
            AlertKind.HOTSPOT -> buildList {
                add(table.anomaly)
                a.sigma?.let { add(qty(SpokenNumber.integer(it), table.sigma, table.sigmaGender)) }
                a.backgroundRatio?.let { add(ratio(it)) }
            }
            AlertKind.RATE_OF_RISE -> buildList {
                add(table.rapidRise)
                a.doseRateMicroSvH?.let { add(doseRate(it)) }
            }
            AlertKind.SESSION_DOSE -> listOf(
                a.doseMicroSv?.let { table.sessionDoseReached.replace("{dose}", dose(it)) }
                    ?: table.sessionDoseReached.replace(" {dose}", "").replace("{dose}", ""),
            )
            AlertKind.NO_DATA -> listOf(table.noData)
            AlertKind.CONNECTION_LOST -> listOf(table.connectionLost)
            AlertKind.CONNECTION_RESTORED -> listOf(table.connectionRestored)
            AlertKind.WATCH_LOST -> listOf(table.watchLost)
            AlertKind.WATCH_GUARD_OFF -> listOf(table.watchGuardOff)
            AlertKind.WATCH_RESTORED -> listOf(table.watchRestored)
            AlertKind.DETECTOR_BATTERY -> listOf(withPct(table.detectorBattery, a.percent))
            AlertKind.PHONE_BATTERY -> listOf(withPct(table.phoneBattery, a.percent))
            AlertKind.DETECTOR_TEMPERATURE -> listOf(table.detectorTemperature)
            AlertKind.DEVICE_ALARM -> buildList {
                add(table.deviceAlarm)
                a.doseRateMicroSvH?.let { add(doseRate(it)) }
            }
            AlertKind.BACK_TO_NORMAL -> buildList {
                add(table.backToNormal)
                a.doseRateMicroSvH?.let { add(doseRate(it)) }
            }
        }
        // A DOSE_RATE alert with level NONE and no value is a caller bug; still say something.
        return sentence(parts.filter { it.isNotBlank() }.ifEmpty { listOf(levelWord(AlarmLevel.WARNING)) })
    }

    private fun withPct(template: String, pct: Int?): String =
        if (pct == null) template.replace(" {pct}", "").replace("{pct}", "")
        else template.replace("{pct}", percent(pct.toDouble()))

    private fun levelWord(level: AlarmLevel) = table.level[level].orEmpty()

    /** Rock measurement in progress: "Measuring, thirty seconds, plus minus five percent". */
    fun rockProgress(elapsedS: Int, relErrPct: Double?): String {
        val s = qty(SpokenNumber(elapsedS.coerceAtLeast(0).toLong()), table.seconds, table.secondsGender)
        val parts = mutableListOf(table.rockMeasuring.replace("{s}", s))
        relErrPct?.let { parts += relError(it) }
        return sentence(parts)
    }

    /** Rock measurement settled: "Rock measured, 2.5 µSv/h, 12 × background, ± 3 %". */
    fun rockSettled(doseRateMicroSvH: Double, backgroundRatio: Double?, relErrPct: Double?): String {
        val parts = mutableListOf(table.rockSettled, doseRate(doseRateMicroSvH))
        backgroundRatio?.let { parts += ratio(it) }
        relErrPct?.let { parts += relError(it) }
        return sentence(parts)
    }

    /** "Find marked" / "Find number seven marked". */
    fun findMarked(number: Int? = null): String = sentence(
        listOf(
            if (number == null) table.findMarked
            else table.findMarkedNumbered.replace(
                "{n}",
                table.labelOne?.takeIf { number == 1 } ?: nums.integer(number.toLong(), Gender.MASCULINE),
            ),
        ),
    )

    fun muted(): String = sentence(listOf(table.muted))
    fun unmuted(): String = sentence(listOf(table.unmuted))
    fun noDetector(): String = sentence(listOf(table.noDetector))

    private fun sentence(parts: List<String>): String {
        val s = parts.joinToString(", ")
        return s.replaceFirstChar { if (it.isLowerCase()) it.titlecase(table.language.locale) else it.toString() }
    }

    companion object {
        /** Convenience: the builder for a BCP-47 tag, English if the language has no table. */
        fun forTag(tag: String?, unit: DoseRateUnit = DoseRateUnit.MICRO_SV_H): PhraseBuilder =
            PhraseBuilder(SpeechLanguage.forTag(tag ?: Locale.getDefault().toLanguageTag()) ?: SpeechLanguage.EN, unit)
    }
}
