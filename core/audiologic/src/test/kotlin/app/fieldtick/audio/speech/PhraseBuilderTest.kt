package app.fieldtick.audio.speech

import app.fieldtick.audio.AlertKind
import app.fieldtick.audio.AudioAlert
import app.fieldtick.audio.SpokenReading
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.AnnounceItem
import app.fieldtick.model.DoseRateUnit
import app.fieldtick.model.Trend
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PhraseBuilderTest {

    private val en = PhraseBuilder(SpeechLanguage.EN)
    private val cs = PhraseBuilder(SpeechLanguage.CS)
    private val sk = PhraseBuilder(SpeechLanguage.SK)
    private val defaultItems = setOf(AnnounceItem.DOSE_RATE, AnnounceItem.BACKGROUND_RATIO, AnnounceItem.TREND)

    @Test
    fun rounding() {
        assertThat(SpokenNumber.of(0.2543).toString()).isEqualTo("0.25")
        assertThat(SpokenNumber.of(0.0853).toString()).isEqualTo("0.085")
        assertThat(SpokenNumber.of(2.47).toString()).isEqualTo("2.5")
        assertThat(SpokenNumber.of(1.0).toString()).isEqualTo("1")
        assertThat(SpokenNumber.of(25.3).toString()).isEqualTo("25")
        assertThat(SpokenNumber.of(156.0).toString()).isEqualTo("160")
        assertThat(SpokenNumber.of(0.0).toString()).isEqualTo("0")
        assertThat(SpokenNumber.of(-3.0).toString()).isEqualTo("0")
        assertThat(SpokenNumber.of(Double.NaN).toString()).isEqualTo("0")
        assertThat(SpokenNumber.of(0.05).fraction).isEqualTo("05")
    }

    @Test
    fun englishNumbers() {
        assertThat(EnglishNumbers.integer(0)).isEqualTo("zero")
        assertThat(EnglishNumbers.integer(13)).isEqualTo("thirteen")
        assertThat(EnglishNumbers.integer(40)).isEqualTo("forty")
        assertThat(EnglishNumbers.integer(125)).isEqualTo("one hundred twenty five")
        assertThat(EnglishNumbers.integer(2_500)).isEqualTo("two thousand five hundred")
        assertThat(EnglishNumbers.number(SpokenNumber.of(0.25))).isEqualTo("zero point two five")
        assertThat(EnglishNumbers.number(SpokenNumber.of(0.05))).isEqualTo("zero point zero five")
    }

    @Test
    fun czechNumbers() {
        assertThat(CzechNumbers.integer(1)).isEqualTo("jeden")
        assertThat(CzechNumbers.integer(1, Gender.FEMININE)).isEqualTo("jedna")
        assertThat(CzechNumbers.integer(2, Gender.FEMININE)).isEqualTo("dvě")
        assertThat(CzechNumbers.integer(21)).isEqualTo("dvacet jedna")
        assertThat(CzechNumbers.integer(22, Gender.NEUTER)).isEqualTo("dvacet dva")
        assertThat(CzechNumbers.integer(200)).isEqualTo("dvě stě")
        assertThat(CzechNumbers.integer(340)).isEqualTo("tři sta čtyřicet")
        assertThat(CzechNumbers.integer(1_500)).isEqualTo("tisíc pět set")
        assertThat(CzechNumbers.integer(3_000)).isEqualTo("tři tisíce")
        assertThat(CzechNumbers.integer(12_000)).isEqualTo("dvanáct tisíc")
        assertThat(CzechNumbers.number(SpokenNumber.of(0.25))).isEqualTo("nula celá dvacet pět")
        assertThat(CzechNumbers.number(SpokenNumber.of(1.5))).isEqualTo("jedna celá pět")
        assertThat(CzechNumbers.number(SpokenNumber.of(2.5))).isEqualTo("dvě celé pět")
        assertThat(CzechNumbers.number(SpokenNumber.of(5.5))).isEqualTo("pět celých pět")
        assertThat(CzechNumbers.number(SpokenNumber.of(0.05))).isEqualTo("nula celá nula pět")
        assertThat(CzechNumbers.number(SpokenNumber.of(0.2))).isEqualTo("nula celá dvě")
    }

    @Test
    fun slovakNumbers() {
        assertThat(SlovakNumbers.integer(2)).isEqualTo("dva")
        assertThat(SlovakNumbers.integer(2, Gender.FEMININE)).isEqualTo("dve")
        assertThat(SlovakNumbers.integer(25)).isEqualTo("dvadsaťpäť")
        assertThat(SlovakNumbers.integer(21, Gender.FEMININE)).isEqualTo("dvadsaťjeden")
        assertThat(SlovakNumbers.integer(22, Gender.NEUTER)).isEqualTo("dvadsaťdva")
        assertThat(SlovakNumbers.integer(300)).isEqualTo("tristo")
        assertThat(SlovakNumbers.integer(2_000)).isEqualTo("dvetisíc")
        assertThat(SlovakNumbers.number(SpokenNumber.of(0.25))).isEqualTo("nula celá dvadsaťpäť")
        assertThat(SlovakNumbers.number(SpokenNumber.of(2.5))).isEqualTo("dve celé päť")
        assertThat(SlovakNumbers.number(SpokenNumber.of(7.5))).isEqualTo("sedem celých päť")
    }

    @Test
    fun englishReading() {
        val r = SpokenReading(doseRateMicroSvH = 0.2512, cps = 40.0, backgroundRatio = 3.04, trend = Trend.RISING)
        assertThat(en.reading(r, defaultItems))
            .isEqualTo("Zero point two five micro sieverts per hour, three times background, rising")
        assertThat(en.doseRate(1.0)).isEqualTo("one micro sievert per hour")
        assertThat(en.cps(40.0)).isEqualTo("forty C P S")
    }

    @Test
    fun czechPluralForms() {
        assertThat(cs.doseRate(1.0)).isEqualTo("jeden mikrosievert za hodinu")
        assertThat(cs.doseRate(3.0)).isEqualTo("tři mikrosieverty za hodinu")
        assertThat(cs.doseRate(12.0)).isEqualTo("dvanáct mikrosievertů za hodinu")
        assertThat(cs.doseRate(0.25)).isEqualTo("nula celá dvacet pět mikrosievertu za hodinu")
        assertThat(cs.percent(1.0)).isEqualTo("jedno procento")
        assertThat(cs.percent(2.0)).isEqualTo("dvě procenta")
        assertThat(cs.percent(20.0)).isEqualTo("dvacet procent")
        assertThat(cs.reading(SpokenReading(0.25, backgroundRatio = 3.0, trend = Trend.FALLING), defaultItems))
            .isEqualTo("Nula celá dvacet pět mikrosievertu za hodinu, tři krát pozadí, klesá")
    }

    @Test
    fun slovakPluralForms() {
        assertThat(sk.doseRate(1.0)).isEqualTo("jeden mikrosievert za hodinu")
        assertThat(sk.doseRate(4.0)).isEqualTo("štyri mikrosieverty za hodinu")
        assertThat(sk.doseRate(25.0)).isEqualTo("dvadsaťpäť mikrosievertov za hodinu")
        assertThat(sk.doseRate(2.5)).isEqualTo("dve celé päť mikrosievertu za hodinu")
        assertThat(sk.percent(3.0)).isEqualTo("tri percentá")
        assertThat(sk.percent(10.0)).isEqualTo("desať percent")
        assertThat(sk.percent(21.0)).isEqualTo("dvadsaťjeden percent")
        assertThat(sk.rockProgress(22, null)).isEqualTo("Meriam, dvadsaťdva sekúnd")
        assertThat(cs.percent(22.0)).isEqualTo("dvacet dva procent")
    }

    @Test
    fun unitsFollowDisplayUnit() {
        val nano = PhraseBuilder(SpeechLanguage.EN, DoseRateUnit.NANO_SV_H)
        assertThat(nano.doseRate(0.25)).isEqualTo("two hundred fifty nano sieverts per hour")
        val roentgen = PhraseBuilder(SpeechLanguage.CS, DoseRateUnit.MICRO_R_H)
        assertThat(roentgen.doseRate(0.25)).isEqualTo("dvacet pět mikrorentgenů za hodinu")
    }

    @Test
    fun ratioNearOneSaysBackgroundLevel() {
        assertThat(en.ratio(1.1)).isEqualTo("background level")
        assertThat(en.ratio(0.9)).isEqualTo("background level")
        assertThat(en.ratio(2.5)).isEqualTo("two point five times background")
        assertThat(cs.ratio(2.5)).isEqualTo("dvě celé pět krát pozadí")
    }

    @Test
    fun readingWithNothingSaysWaiting() {
        assertThat(en.reading(SpokenReading(), defaultItems)).isEqualTo("Waiting for data")
        assertThat(cs.reading(SpokenReading(), defaultItems)).isEqualTo("Čekám na data")
    }

    @Test
    fun alerts() {
        assertThat(en.alert(AudioAlert(AlertKind.DOSE_RATE, AlarmLevel.WARNING, doseRateMicroSvH = 12.3)))
            .isEqualTo("Warning, twelve micro sieverts per hour")
        assertThat(en.alert(AudioAlert(AlertKind.DOSE_RATE, AlarmLevel.DANGER, doseRateMicroSvH = 120.0)))
            .isEqualTo("High alarm, one hundred twenty micro sieverts per hour, above your alarm level")
        assertThat(en.alert(AudioAlert(AlertKind.RELATIVE, AlarmLevel.NOTICE, backgroundRatio = 3.2)))
            .isEqualTo("Interesting, three point two times background")
        assertThat(cs.alert(AudioAlert(AlertKind.RELATIVE, AlarmLevel.WARNING, backgroundRatio = 11.0)))
            .isEqualTo("Horké, jedenáct krát pozadí")
        assertThat(cs.alert(AudioAlert(AlertKind.HOTSPOT, AlarmLevel.NOTICE, sigma = 5.2)))
            .isEqualTo("Anomálie, pět sigma")
        assertThat(sk.alert(AudioAlert(AlertKind.CONNECTION_LOST, AlarmLevel.CONNECTION_LOST)))
            .isEqualTo("Spojenie s detektorom stratené")
        assertThat(cs.alert(AudioAlert(AlertKind.DETECTOR_BATTERY, AlarmLevel.WARNING, percent = 20)))
            .isEqualTo("Baterie detektoru dvacet procent")
        assertThat(en.alert(AudioAlert(AlertKind.PHONE_BATTERY, AlarmLevel.WARNING)))
            .isEqualTo("Phone battery")
        assertThat(en.alert(AudioAlert(AlertKind.SESSION_DOSE, AlarmLevel.NOTICE, doseMicroSv = 10.0)))
            .isEqualTo("Session dose ten micro sieverts reached")
        assertThat(sk.alert(AudioAlert(AlertKind.BACK_TO_NORMAL, AlarmLevel.NONE)))
            .isEqualTo("Opäť v norme")
        assertThat(en.alert(AudioAlert(AlertKind.WATCH_LOST, AlarmLevel.NOTICE))).isEqualTo("Watch not connected")
        assertThat(cs.alert(AudioAlert(AlertKind.WATCH_RESTORED, AlarmLevel.NONE))).isEqualTo("Hodinky připojeny")
        // Every kind and level produces a non-blank phrase in every language.
        for (lang in SpeechLanguage.entries) {
            val pb = PhraseBuilder(lang)
            for (k in AlertKind.entries) for (l in AlarmLevel.entries) {
                assertThat(pb.alert(AudioAlert(k, l))).isNotEmpty()
                assertThat(pb.alert(AudioAlert(k, l, 1.5, 3.0, 4.5, 15, 2.0))).doesNotContain("{")
            }
        }
    }

    @Test
    fun rockAndFindPhrases() {
        assertThat(en.rockProgress(30, 5.0)).isEqualTo("Measuring, thirty seconds, plus minus five percent")
        assertThat(cs.rockProgress(2, 12.4)).isEqualTo("Měřím, dvě sekundy, plus minus dvanáct procent")
        assertThat(cs.rockProgress(1, null)).isEqualTo("Měřím, jedna sekunda")
        assertThat(sk.rockProgress(45, null)).isEqualTo("Meriam, štyridsaťpäť sekúnd")
        assertThat(en.rockSettled(2.47, 12.0, 3.0))
            .isEqualTo("Rock measured, two point five micro sieverts per hour, twelve times background, plus minus three percent")
        assertThat(cs.findMarked(7)).isEqualTo("Nález číslo sedm označen")
        assertThat(cs.findMarked(1)).isEqualTo("Nález číslo jedna označen")
        assertThat(sk.findMarked(2)).isEqualTo("Nález číslo dva označený")
        assertThat(en.findMarked(12)).isEqualTo("Find number twelve marked")
        assertThat(en.findMarked()).isEqualTo("Find marked")
    }

    @Test
    fun languageForTag() {
        assertThat(SpeechLanguage.forTag("cs-CZ")).isEqualTo(SpeechLanguage.CS)
        assertThat(SpeechLanguage.forTag("sk")).isEqualTo(SpeechLanguage.SK)
        assertThat(SpeechLanguage.forTag("en-US")).isEqualTo(SpeechLanguage.EN)
        assertThat(SpeechLanguage.forTag("de-DE")).isNull()
        assertThat(SpeechLanguage.forTag(null)).isNull()
    }
}
