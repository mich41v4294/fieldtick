package app.fieldtick.live

import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.DoseRateUnit
import app.fieldtick.model.LinkState
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.util.Locale

class LiveFormatTest {
    private val L = Locale.ROOT

    @Test fun doseRateKeepsAboutThreeSignificantDigits() {
        assertThat(LiveFormat.doseRate(0.0849, locale = L)).isEqualTo("0.085")
        assertThat(LiveFormat.doseRate(0.123, locale = L)).isEqualTo("0.12")
        assertThat(LiveFormat.doseRate(1.234, locale = L)).isEqualTo("1.23")
        assertThat(LiveFormat.doseRate(15.24, locale = L)).isEqualTo("15.2")
        assertThat(LiveFormat.doseRate(152.4, locale = L)).isEqualTo("152")
        assertThat(LiveFormat.doseRate(12_345.0, locale = L)).isEqualTo("12.3") // mSv/h
    }

    @Test fun doseRateConvertsUnits() {
        assertThat(LiveFormat.doseRate(0.12, DoseRateUnit.NANO_SV_H, L)).isEqualTo("120")
        assertThat(LiveFormat.doseRate(0.12, DoseRateUnit.MICRO_R_H, L)).isEqualTo("12.0")
    }

    @Test fun decimalSeparatorFollowsLocale() {
        assertThat(LiveFormat.doseRate(0.12, locale = Locale.forLanguageTag("cs-CZ"))).isEqualTo("0,12")
    }

    /** Chart threshold labels: "×3.0" → "×3" in every locale (was "×3,0" in Czech). */
    @Test fun trimZerosHandlesBothDecimalSeparators() {
        assertThat("×3.0".trimZeros()).isEqualTo("×3")
        assertThat("×3,0".trimZeros()).isEqualTo("×3")
        assertThat("2,50".trimZeros()).isEqualTo("2,5")
        assertThat("2.51".trimZeros()).isEqualTo("2.51")
        assertThat("100".trimZeros()).isEqualTo("100")
        assertThat("×240".trimZeros()).isEqualTo("×240")
        assertThat("12\u202F000".trimZeros()).isEqualTo("12\u202F000")
    }

    @Test fun doseRateScalesTheUnitAndNeverShowsFourDigits() {
        assertThat(LiveFormat.doseRateText(999.4, locale = L)).isEqualTo("999\u00A0\u03BCSv/h")
        assertThat(LiveFormat.doseRateText(999.5, locale = L)).isEqualTo("1.00\u00A0mSv/h")
        assertThat(LiveFormat.doseRate(999.5, locale = L)).isEqualTo("1.00")
        assertThat(LiveFormat.doseRateUnit(999.5)).isEqualTo("mSv/h")
        assertThat(LiveFormat.doseRateText(1_500_000.0, locale = L)).isEqualTo("1.50\u00A0Sv/h")
        assertThat(LiveFormat.doseText(999.5, L)).isEqualTo("1.00\u00A0mSv")
        assertThat(LiveFormat.doseUnit(0.5)).isEqualTo("\u03BCSv")
        assertThat(LiveFormat.doseRateLike(40.0, 1234.0, locale = L)).isEqualTo("0.040")
    }

    @Test fun cpsRatioSigma() {
        assertThat(LiveFormat.cps(18.44, L)).isEqualTo("18.4")
        assertThat(LiveFormat.cps(2280.0, L)).isEqualTo("2.28k")
        assertThat(LiveFormat.cps(12_280.0, L)).isEqualTo("12.3k")
        assertThat(LiveFormat.ratio(4.11, L)).isEqualTo("×4.1")
        assertThat(LiveFormat.ratio(126.7, L)).isEqualTo("×127")
        assertThat(LiveFormat.sigma(4.24, L)).isEqualTo("+4.2σ")
        assertThat(LiveFormat.sigma(-0.8, L)).isEqualTo("−0.8σ")
        assertThat(LiveFormat.sigma(93.6, L)).isEqualTo("+94σ")
        assertThat(LiveFormat.relErr(0.3)).isEqualTo("±1%")
        assertThat(LiveFormat.relErr(12.4)).isEqualTo("±12%")
    }

    @Test fun durationDistanceAge() {
        assertThat(LiveFormat.duration(0)).isEqualTo("0:00")
        assertThat(LiveFormat.duration(64_000)).isEqualTo("1:04")
        assertThat(LiveFormat.duration(47 * 60_000L + 12_000)).isEqualTo("47:12")
        assertThat(LiveFormat.duration(3_723_000)).isEqualTo("1:02:03")
        assertThat(LiveFormat.duration(-5)).isEqualTo("0:00")
        assertThat(LiveFormat.distance(35.4, L)).isEqualTo("35\u00A0m")
        assertThat(LiveFormat.distance(2_340.0, L)).isEqualTo("2.3\u00A0km")
        assertThat(LiveFormat.distance(12_600.0, L)).isEqualTo("13\u00A0km")
        assertThat(LiveFormat.age(500)).isEqualTo("0\u00A0s")
        assertThat(LiveFormat.age(23_000)).isEqualTo("23\u00A0s")
        assertThat(LiveFormat.age(4 * 60_000)).isEqualTo("4\u00A0min")
        assertThat(LiveFormat.age(2 * 3_600_000)).isEqualTo("2\u00A0h")
    }

    @Test fun latLon() {
        assertThat(LiveFormat.latLon(49.195321, 16.608312)).isEqualTo("49.1953° N, 16.6083° E")
        assertThat(LiveFormat.latLon(-1.5, -70.25)).isEqualTo("1.5000° S, 70.2500° W")
    }

    @Test fun spokenValuesAreCoarseSoLiveRegionDoesNotChatter() {
        assertThat(LiveFormat.twoSig(0.1234, L)).isEqualTo("0.12")
        assertThat(LiveFormat.twoSig(0.1281, L)).isEqualTo("0.13")
        assertThat(LiveFormat.twoSig(0.0847, L)).isEqualTo("0.085")
        assertThat(LiveFormat.twoSig(1.37, L)).isEqualTo("1.4")
        assertThat(LiveFormat.twoSig(18.4, L)).isEqualTo("18")
        assertThat(LiveFormat.twoSig(2280.0, L)).isEqualTo("2300")
        // Small jitter around a value does not change the spoken text.
        assertThat(LiveFormat.spokenDoseRate(0.121, DoseRateUnit.MICRO_SV_H, L))
            .isEqualTo(LiveFormat.spokenDoseRate(0.124, DoseRateUnit.MICRO_SV_H, L))
    }

    @Test fun nonFiniteValuesShowDashAndNeverThrow() {
        assertThat(LiveFormat.significant(Double.NaN)).isEqualTo("–")
        assertThat(LiveFormat.cps(Double.NaN)).isEqualTo("–")
        assertThat(LiveFormat.cps(Double.POSITIVE_INFINITY)).isEqualTo("–")
        assertThat(LiveFormat.ratio(Double.NaN)).isEqualTo("–")
        assertThat(LiveFormat.ratio(Double.POSITIVE_INFINITY)).isEqualTo("–")
        assertThat(LiveFormat.sigma(Double.NaN)).isEqualTo("–")
        assertThat(LiveFormat.relErr(Double.NaN)).isEqualTo("±?")
        assertThat(LiveFormat.relErr(Double.POSITIVE_INFINITY)).isEqualTo("±?")
        assertThat(LiveFormat.relErr(5_000.0)).isEqualTo("±999%")
        assertThat(LiveFormat.distance(Double.NaN)).isEqualTo("–")
        assertThat(LiveFormat.significant(1e300)).isEqualTo("–")
    }

    @Test fun bracketsFollowTheRoundedValue() {
        val L = Locale.ROOT
        assertThat(LiveFormat.significant(9.996, L)).isEqualTo("10.0")
        assertThat(LiveFormat.significant(99.96, L)).isEqualTo("100")
        assertThat(LiveFormat.significant(0.09996, L)).isEqualTo("0.10")
        assertThat(LiveFormat.cps(99.96, L)).isEqualTo("100")
        assertThat(LiveFormat.ratio(9.97, L)).isEqualTo("×10")
        assertThat(LiveFormat.sigma(9.97, L)).isEqualTo("+10σ")
        assertThat(LiveFormat.distance(999.7, L)).isEqualTo("1.0\u00A0km")
        assertThat(LiveFormat.distance(9_960.0, L)).isEqualTo("10\u00A0km")
    }

    @Test fun middleEllipsisKeepsHeadAndSerialTail() {
        val name = "RC-110-000001"
        assertThat(LiveFormat.middleEllipsis(name) { it.length <= 20 }).isEqualTo(name)
        assertThat(LiveFormat.middleEllipsis(name) { it.length <= 11 }).isEqualTo("RC-110-…001")
        assertThat(LiveFormat.middleEllipsis(name) { it.length <= 8 }).isEqualTo("RC-1…001")
        assertThat(LiveFormat.middleEllipsis(name) { false }).isEqualTo("R…1")
    }

    @Test fun shortDeviceNameKeepsModelAndSerialTail() {
        assertThat(LiveFormat.shortDeviceName("RC-110", "001234")).isEqualTo("RC-110\u00A0…234")
        assertThat(LiveFormat.shortDeviceName("RC-110", "RC-110-009876")).isEqualTo("RC-110\u00A0…876")
        assertThat(LiveFormat.shortDeviceName("RC-102", "42")).isEqualTo("RC-102\u00A0…42")
        assertThat(LiveFormat.shortDeviceName("RC-110", "---")).isEqualTo("RC-110")
        assertThat(LiveFormat.shortDeviceName("   ", "001234")).isNull()
    }
}

class ChartMathTest {
    private fun pt(t: Long, v: Double, err: Double = 10.0) = HistoryPoint(t, v, err, v / 150, err)

    @Test fun splitsRunsAtGaps() {
        val h = (0L..9L).map { pt(it * 1000, 10.0) } + (20L..29L).map { pt(it * 1000, 10.0) }
        val runs = ChartMath.prepare(h, 0, 30_000, 1000, { it.cps }, { it.cpsErrPct })
        assertThat(runs).hasSize(2)
        assertThat(runs[0].last().wallMs).isEqualTo(9_000)
        assertThat(runs[1].first().wallMs).isEqualTo(20_000)
    }

    @Test fun downsamplesToBucketCountAndKeepsPeaks() {
        val h = (0 until 3600).map { pt(it * 1000L, if (it == 1800) 500.0 else 20.0) }
        val runs = ChartMath.prepare(h, 0, 3_600_000, 300, { it.cps }, { it.cpsErrPct })
        val pts = runs.flatten()
        assertThat(pts.size).isAtMost(301)
        assertThat(pts.maxOf { it.peak }).isEqualTo(500.0)
        // Band edges come from the relative error.
        val p = pts.first()
        assertThat(p.hi).isWithin(1e-9).of(22.0)
        assertThat(p.lo).isWithin(1e-9).of(18.0)
    }

    @Test fun windowingUsesOnePointLeftOfWindow() {
        val h = (0L..100L).map { pt(it * 1000, it.toDouble()) }
        val runs = ChartMath.prepare(h, 50_500, 100_000, 10_000, { it.cps }, { 0.0 })
        assertThat(runs.single().first().wallMs).isEqualTo(50_000)
        assertThat(runs.single().last().wallMs).isEqualTo(100_000)
    }

    @Test fun bucketsHoldMeanTimeMeanValueBandAndPeak() {
        // Ten one-second points over two buckets of 5 s: the point at exactly 5 s starts the second bucket.
        val h = (0L..9L).map { pt(it * 1000, (it + 1).toDouble()) }
        val pts = ChartMath.prepare(h, 0, 10_000, 2, { it.cps }, { 10.0 }).single()
        assertThat(pts).hasSize(2)
        assertThat(pts[0].wallMs).isEqualTo(2_000)
        assertThat(pts[0].value).isWithin(1e-9).of(3.0)
        assertThat(pts[0].lo).isWithin(1e-9).of(0.9)
        assertThat(pts[0].hi).isWithin(1e-9).of(5.5)
        assertThat(pts[0].peak).isEqualTo(5.0)
        assertThat(pts[1].wallMs).isEqualTo(7_000)
        assertThat(pts[1].value).isWithin(1e-9).of(8.0)
        assertThat(pts[1].lo).isWithin(1e-9).of(5.4)
        assertThat(pts[1].hi).isWithin(1e-9).of(11.0)
        assertThat(pts[1].peak).isEqualTo(10.0)
    }

    @Test fun emptyInputs() {
        assertThat(ChartMath.prepare(emptyList(), 0, 1000, 10, { it.cps }, { 0.0 })).isEmpty()
        assertThat(ChartMath.prepare(listOf(pt(0, 1.0)), 10, 5, 10, { it.cps }, { 0.0 })).isEmpty()
    }

    @Test fun skipsNonFinite() {
        val h = listOf(pt(0, 1.0), pt(1000, Double.NaN), pt(2000, 3.0))
        assertThat(ChartMath.prepare(h, 0, 2000, 100, { it.cps }, { 0.0 }).flatten().map { it.value }).containsExactly(1.0, 3.0)
    }

    @Test fun linearScaleHasNiceSteps() {
        val s = ChartMath.scale(0.08, 0.43, log = false)
        assertThat(s.min).isEqualTo(0.0)
        assertThat(s.step).isWithin(1e-12).of(0.2)
        assertThat(s.max).isWithin(1e-12).of(0.6)
        assertThat(ChartMath.ticks(s)).hasSize(4)
        assertThat(ChartMath.tickLabel(0.0, s)).isEqualTo("0")
        assertThat(ChartMath.tickLabel(0.4, s, Locale.ROOT)).isEqualTo("0.4")
        assertThat(ChartMath.tickLabel(0.4, s, Locale.forLanguageTag("cs-CZ"))).isEqualTo("0,4")
        val big = ChartMath.scale(10.0, 2_300.0, log = false)
        assertThat(big.step).isEqualTo(1000.0)
        assertThat(ChartMath.tickLabel(2000.0, big)).isEqualTo("2000")
        val quarter = ChartMath.scale(0.0, 0.9, log = false)
        assertThat(quarter.step).isWithin(1e-12).of(0.25)
        assertThat(ChartMath.tickLabel(0.75, quarter, Locale.ROOT)).isEqualTo("0.75")
        val s250 = ChartMath.Scale(0.0, 1000.0, false, 250.0)
        assertThat(ChartMath.tickLabel(750.0, s250)).isEqualTo("750")
    }

    @Test fun nonFiniteErrorDoesNotPoisonTheBand() {
        val h = listOf(pt(0, 10.0, Double.POSITIVE_INFINITY), pt(1000, 12.0, Double.NaN))
        val pts = ChartMath.prepare(h, 0, 1000, 100, { it.cps }, { it.cpsErrPct }).flatten()
        assertThat(pts.all { it.lo.isFinite() && it.hi.isFinite() }).isTrue()
    }

    @Test fun logScaleSpansDecadesAndClampsAtFloor() {
        val s = ChartMath.scale(0.08, 15.6, log = true)
        assertThat(s.min).isWithin(1e-12).of(0.01)
        assertThat(s.max).isWithin(1e-9).of(100.0)
        assertThat(s.fraction(0.0)).isEqualTo(0f) // clamped, no -Infinity
        assertThat(s.fraction(1.0)).isWithin(1e-6f).of(0.5f)
        assertThat(ChartMath.ticks(s)).hasSize(5)
        assertThat(ChartMath.tickLabel(0.01, s)).isEqualTo("0.01")
        assertThat(ChartMath.tickLabel(10.0, s)).isEqualTo("10")
    }

    @Test fun linearFractionClamps() {
        val s = ChartMath.Scale(0.0, 10.0, false, 2.5)
        assertThat(s.fraction(5.0)).isEqualTo(0.5f)
        assertThat(s.fraction(50.0)).isEqualTo(1f)
        assertThat(s.fraction(-1.0)).isEqualTo(0f)
    }
}

class LiveVisualsTest {
    @Test fun morphFollowsLevelOrIntensity() {
        assertThat(LiveVisuals.morphProgress(AlarmLevel.NONE, null)).isEqualTo(0f)
        assertThat(LiveVisuals.morphProgress(AlarmLevel.NOTICE, null)).isEqualTo(1f)
        assertThat(LiveVisuals.morphProgress(AlarmLevel.DANGER, null)).isEqualTo(2f)
        assertThat(LiveVisuals.morphProgress(AlarmLevel.NONE, 0.5f)).isEqualTo(1f)
        assertThat(LiveVisuals.morphProgress(AlarmLevel.NONE, 7f)).isEqualTo(2f)
    }

    @Test fun lostOrStaleNeverShowsAValue() {
        val m = { l: LinkState, r: Boolean, a: AlarmLevel -> LiveVisuals.heroMode(l, r, a) }
        assertThat(m(LinkState.CONNECTED, true, AlarmLevel.NONE)).isEqualTo(LiveVisuals.HeroMode.VALUE)
        assertThat(m(LinkState.CONNECTED, true, AlarmLevel.CONNECTION_LOST)).isEqualTo(LiveVisuals.HeroMode.NO_DATA)
        assertThat(m(LinkState.NO_DATA, true, AlarmLevel.NONE)).isEqualTo(LiveVisuals.HeroMode.NO_DATA)
        assertThat(m(LinkState.RECONNECTING, true, AlarmLevel.NONE)).isEqualTo(LiveVisuals.HeroMode.RECONNECTING)
        assertThat(m(LinkState.CONNECTING, false, AlarmLevel.NONE)).isEqualTo(LiveVisuals.HeroMode.CONNECTING)
        assertThat(m(LinkState.DISCONNECTED, true, AlarmLevel.NONE)).isEqualTo(LiveVisuals.HeroMode.DISCONNECTED)
        assertThat(m(LinkState.CONNECTED, false, AlarmLevel.NONE)).isEqualTo(LiveVisuals.HeroMode.WAITING)
    }

    @Test fun aBriefReconnectKeepsTheFreshValueButALongerOneShowsReconnecting() {
        val m = { ageMs: Long? -> LiveVisuals.heroMode(LinkState.RECONNECTING, true, AlarmLevel.NONE, readingAgeMs = ageMs) }
        assertThat(m(800)).isEqualTo(LiveVisuals.HeroMode.VALUE)
        assertThat(m(LiveVisuals.RECONNECT_HOLD_MS)).isEqualTo(LiveVisuals.HeroMode.VALUE)
        assertThat(m(LiveVisuals.RECONNECT_HOLD_MS + 1)).isEqualTo(LiveVisuals.HeroMode.RECONNECTING)
        assertThat(m(null)).isEqualTo(LiveVisuals.HeroMode.RECONNECTING)
        // Never without a reading, and never over a connection-lost alarm.
        assertThat(LiveVisuals.heroMode(LinkState.RECONNECTING, false, AlarmLevel.NONE, readingAgeMs = 500)).isEqualTo(LiveVisuals.HeroMode.RECONNECTING)
        assertThat(LiveVisuals.heroMode(LinkState.RECONNECTING, true, AlarmLevel.CONNECTION_LOST, readingAgeMs = 500)).isEqualTo(LiveVisuals.HeroMode.NO_DATA)
        assertThat(LiveVisuals.RECONNECT_HOLD_MS).isLessThan(LiveVisuals.DEFAULT_STALE_MS)
    }

    @Test fun staleReadingBecomesNoData() {
        val m = LiveVisuals.heroMode(LinkState.CONNECTED, true, AlarmLevel.NONE, readingAgeMs = 4_000)
        assertThat(m).isEqualTo(LiveVisuals.HeroMode.VALUE)
        assertThat(LiveVisuals.heroMode(LinkState.CONNECTED, true, AlarmLevel.NONE, readingAgeMs = 6_000))
            .isEqualTo(LiveVisuals.HeroMode.NO_DATA)
    }

    @Test fun reannounceHysteresis() {
        assertThat(LiveVisuals.shouldReannounce(0.121, 0.124)).isFalse()
        assertThat(LiveVisuals.shouldReannounce(0.121, 0.144)).isFalse()
        assertThat(LiveVisuals.shouldReannounce(0.121, 0.152)).isTrue()
        assertThat(LiveVisuals.shouldReannounce(0.121, 0.09)).isTrue()
        assertThat(LiveVisuals.shouldReannounce(0.0, 0.1)).isTrue()
        assertThat(LiveVisuals.shouldReannounce(Double.NaN, 0.1)).isTrue()
        assertThat(LiveVisuals.shouldReannounce(Double.NaN, Double.NaN)).isFalse()
    }

    @Test fun levelForLadder() {
        val ladder = listOf(Threshold(1.0, AlarmLevel.NOTICE), Threshold(10.0, AlarmLevel.WARNING), Threshold(100.0, AlarmLevel.DANGER))
        assertThat(LiveVisuals.levelFor(0.5, ladder)).isEqualTo(AlarmLevel.NONE)
        assertThat(LiveVisuals.levelFor(1.0, ladder)).isEqualTo(AlarmLevel.NOTICE)
        assertThat(LiveVisuals.levelFor(15.0, ladder)).isEqualTo(AlarmLevel.WARNING)
        assertThat(LiveVisuals.levelFor(150.0, ladder.reversed())).isEqualTo(AlarmLevel.DANGER)
    }

    @Test fun contentColourPicksReadableInk() {
        assertThat(bestContent(androidx.compose.ui.graphics.Color(0xFFC77700))).isEqualTo(androidx.compose.ui.graphics.Color.Black)
        assertThat(bestContent(androidx.compose.ui.graphics.Color(0xFF6A1B9A))).isEqualTo(androidx.compose.ui.graphics.Color.White)
        assertThat(bestContent(androidx.compose.ui.graphics.Color(0xFFB71C1C))).isEqualTo(androidx.compose.ui.graphics.Color.White)
    }
}
