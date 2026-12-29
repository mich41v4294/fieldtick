package app.fieldtick.export

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.math.cos

class SessionTrimTest {
    private val lat0 = 49.5
    private val lon0 = 15.25
    private val mPerDegLat = 111_195.0

    /** A reading [tS] seconds into the walk, [north]/[east] metres from the made-up origin. */
    private fun p(tS: Int, north: Double, east: Double = 0.0, acc: Double? = 5.25, dose: Double = 0.1): ExportTrackPoint = ExportTrackPoint(
        wallMs = T0 + tS * 1000L,
        lat = lat0 + north / mPerDegLat,
        lon = lon0 + east / (mPerDegLat * cos(Math.toRadians(lat0))),
        accuracyM = acc,
        doseRateMicroSvH = dose,
        cps = dose * 100,
    )

    /** Walk north at 1 m/s for [seconds] s, one fix a second. */
    private fun straight(seconds: Int) = (0..seconds).map { p(it, it.toDouble()) }

    private fun ms(s: Int) = T0 + s * 1000L

    @Test fun offKeepsEverything() {
        val w = SessionTrim.window(straight(600), TrimSpec.OFF)
        assertThat(w).isEqualTo(TrimWindow.ALL)
        assertThat(w.keeps(Long.MIN_VALUE)).isTrue()
        assertThat(SessionTrim.window(emptyList(), TrimSpec(250, 5))).isEqualTo(TrimWindow.ALL)
    }

    @Test fun distanceCutsUntilTheTrackLeavesTheCircleAtEachEnd() {
        val w = SessionTrim.window(straight(1_000), TrimSpec(meters = 250))
        assertThat(w.trimmed).isTrue()
        assertThat(w.blocked).isFalse()
        // The first fix more than 250 m from the start, counting both fixes' 5.25 m accuracy: 261 s; the last one as far from the end: 739 s.
        assertThat(w.fromMs).isEqualTo(ms(261))
        assertThat(w.toMs).isEqualTo(ms(739))
        assertThat(w.startCutMs).isEqualTo(261_000L)
        assertThat(w.endCutMs).isEqualTo(261_000L)
        val kept = SessionTrim.keep(straight(1_000), w) { it.wallMs }
        assertThat(kept.first().wallMs).isEqualTo(ms(261))
        assertThat(kept.last().wallMs).isEqualTo(ms(739))
    }

    @Test fun timeCutsTheFirstAndLastMinutes() {
        val w = SessionTrim.window(straight(1_000), TrimSpec(minutes = 5))
        assertThat(w.fromMs).isEqualTo(ms(300))
        assertThat(w.toMs).isEqualTo(ms(700))
        assertThat(w.blocked).isFalse()
    }

    @Test fun bothRulesTakeTheLongerCutAtEachEnd() {
        // Fast at the start (5 m/s for 100 s = 500 m), slow afterwards (0.4 m/s).
        val pts = (0..100).map { p(it, it * 5.0) } + (101..2_000).map { p(it, 500 + (it - 100) * 0.4) }
        val w = SessionTrim.window(pts, TrimSpec(meters = 100, minutes = 1))
        // Start: the 100 m circle is left after 23 s, the minute rule cuts 60 s: the minute wins.
        assertThat(w.fromMs).isEqualTo(ms(60))
        // End: 110.5 m (the circle plus both fixes' accuracy) at 0.4 m/s is over 4 minutes, more than the minute: the distance wins.
        assertThat(w.toMs).isEqualTo(ms(1_723))
    }

    @Test fun jitterWhileStandingAtTheDoorDoesNotEndTheCut() {
        // Ten minutes of ±15 m GPS jitter at the start (thousands of metres "walked"), then a straight walk away.
        val jitter = (0 until 600).map { i -> p(i, if (i % 2 == 0) 15.0 else -15.0, if (i % 3 == 0) 12.0 else -12.0) }
        val walk = (600..1_600).map { p(it, (it - 600).toDouble()) }
        val w = SessionTrim.window(jitter + walk, TrimSpec(meters = 250))
        // Along the track 250 m would be used up within the first ten seconds; the circle holds until the walk really leaves.
        assertThat(w.fromMs).isAtLeast(ms(600 + 250))
        assertThat(w.blocked).isFalse()
    }

    @Test fun aCoarseColdStartFixIsNotTheStartPoint() {
        // First fix 400 m off with 500 m accuracy; the real start is the next one.
        val pts = listOf(p(0, -400.0, acc = 500.0)) + (1..1_000).map { p(it, it.toDouble()) }
        val w = SessionTrim.window(pts, TrimSpec(meters = 250))
        assertThat(w.fromMs).isEqualTo(ms(262))
    }

    @Test fun anInaccurateJumpOutOfTheCircleDoesNotEndTheCut() {
        // At 30 s an indoor fix lands 300 m away with 80 m accuracy: 300 - 80 is still inside the 250 m circle.
        val pts = (0..1_000).map { if (it == 30) p(it, 300.0, acc = 80.0) else p(it, it.toDouble()) }
        val w = SessionTrim.window(pts, TrimSpec(meters = 250))
        assertThat(w.fromMs).isEqualTo(ms(261))
    }

    @Test fun aStationarySessionIsBlockedNotEmptied() {
        val pts = (0..3_600).map { p(it, (it % 7).toDouble()) }
        val w = SessionTrim.window(pts, TrimSpec(meters = 100))
        assertThat(w.blocked).isTrue()
        assertThat(SessionTrim.keep(pts, w) { it.wallMs }).isEmpty()
    }

    @Test fun aShortSessionIsBlocked() {
        // 3 minutes, trimmed 5 minutes from each end.
        assertThat(SessionTrim.window(straight(180), TrimSpec(minutes = 5)).blocked).isTrue()
        // 600 m walk, 250 m circles at both ends leave 100 m: fine. 1 km circles leave nothing.
        assertThat(SessionTrim.window(straight(600), TrimSpec(meters = 250)).blocked).isFalse()
        assertThat(SessionTrim.window(straight(600), TrimSpec(meters = 1_000)).blocked).isTrue()
        // Exactly one reading left is not a track either.
        assertThat(SessionTrim.window(straight(600), TrimSpec(minutes = 5)).blocked).isTrue()
        assertThat(SessionTrim.window(straight(601), TrimSpec(minutes = 5)).blocked).isFalse()
    }

    @Test fun unsortedAndDuplicateTimesGiveTheSameWindow() {
        val pts = straight(1_000)
        val shuffled = pts.shuffled(java.util.Random(7)) + pts.take(50)
        assertThat(SessionTrim.window(shuffled, TrimSpec(250, 1))).isEqualTo(SessionTrim.window(pts, TrimSpec(250, 1)))
    }

    @Test fun readingsWithoutPositionCountForTimeOnly() {
        data class R(val t: Long, val lat: Double?, val lon: Double?)
        // GPS comes only after 2 minutes (then 1.5 m/s north); the first 2 minutes have no position.
        val rows = (0..1_000).map { i -> if (i < 120) R(ms(i), null, null) else R(ms(i), lat0 + (i - 120) * 1.5 / mPerDegLat, lon0) }
        val w = SessionTrim.window(rows, TrimSpec(meters = 100), { it.t }, { it.lat }, { it.lon })
        // The circle is around the first fix (120 s); everything before the first fix outside it is cut, positionless rows too.
        assertThat(w.fromMs).isEqualTo(ms(187))
        val kept = SessionTrim.keep(rows, w) { it.t }
        assertThat(kept.none { it.lat == null }).isTrue()
        // A distance trim of a walk without any position does nothing but is not blocked; a time trim still applies.
        val noGps = (0..1_000).map { R(ms(it), null, null) }
        val d = SessionTrim.window(noGps, TrimSpec(meters = 250), { it.t }, { it.lat }, { it.lon })
        assertThat(d.blocked).isFalse()
        assertThat(d.startCutMs).isEqualTo(0)
        val t = SessionTrim.window(noGps, TrimSpec(minutes = 1), { it.t }, { it.lat }, { it.lon })
        assertThat(t.fromMs).isEqualTo(ms(60))
    }

    @Test fun invalidPositionsAreIgnored() {
        val pts = listOf(p(0, 0.0).copy(lat = 0.0, lon = 0.0), p(1, 0.0).copy(lat = Double.NaN)) + (2..1_000).map { p(it, it.toDouble()) }
        val w = SessionTrim.window(pts, TrimSpec(meters = 250))
        // The (0, 0) and NaN fixes neither start the circle nor count as leaving it.
        assertThat(w.fromMs).isEqualTo(ms(263))
    }

    @Test fun aGpsGapStillCutsAtTheFirstFixOutside() {
        // Walk 100 m, lose GPS for 10 minutes, come back 2 km away.
        val pts = (0..100).map { p(it, it.toDouble()) } + (700..1_700).map { p(it, 2_000.0 + (it - 700)) }
        val w = SessionTrim.window(pts, TrimSpec(meters = 250))
        assertThat(w.fromMs).isEqualTo(ms(700))
        assertThat(w.blocked).isFalse()
    }

    @Test fun statsOfTheKeptPart() {
        val pts = (0..1_000).map { p(it, it.toDouble(), dose = if (it == 100) 9.0 else if (it == 500) 2.0 else 0.1) }
        val kept = SessionTrim.keep(pts, SessionTrim.window(pts, TrimSpec(meters = 250))) { it.wallMs }
        val s = SessionTrim.stats(kept, { it.wallMs }, { it.lat }, { it.lon }, { it.accuracyM }, { it.doseRateMicroSvH }, { it.cps })!!
        // The 9 µSv/h reading at 100 s is in the cut part: the kept maximum is the 2 µSv/h one, and that is the hottest spot.
        assertThat(s.maxDoseRate).isEqualTo(2.0)
        assertThat(s.maxCps).isEqualTo(200.0)
        assertThat(s.hottestLat).isWithin(1e-9).of(lat0 + 500 / mPerDegLat)
        assertThat(s.firstMs).isEqualTo(ms(261))
        assertThat(s.lastMs).isEqualTo(ms(739))
        // The jitter filter withholds the last partial gate (~15 m) of a walk that has no Doppler speed.
        assertThat(s.distanceM).isWithin(20.0).of(478.0)
        // 478 s at ~0.1 µSv/h plus the 2 µSv/h peak's two half-seconds.
        assertThat(s.doseMicroSv).isWithin(1e-4).of((478 * 0.1 + 1.9) / 3600.0)
        assertThat(SessionTrim.stats(emptyList<ExportTrackPoint>(), { it.wallMs }, { it.lat }, { it.lon }, { it.accuracyM }, { 0.0 }, { 0.0 })).isNull()
    }

    @Test fun scaledTotalsNeverExceedTheStoredOnes() {
        assertThat(SessionTrim.scaled(stored = 10.0, kept = 5.0, whole = 20.0)).isEqualTo(2.5)
        assertThat(SessionTrim.scaled(stored = 10.0, kept = 30.0, whole = 20.0)).isEqualTo(10.0)
        assertThat(SessionTrim.scaled(stored = 10.0, kept = 3.0, whole = 0.0)).isEqualTo(3.0)
        assertThat(SessionTrim.scaled(stored = Double.NaN, kept = 3.0, whole = 6.0)).isEqualTo(3.0)
    }

    @Test fun aHandSetRangeKeepsExactlyThatPart() {
        val pts = straight(1_000)
        val w = SessionTrim.window(pts, KeptRange(ms(100), ms(900)), { it.wallMs }, { it.lat }, { it.lon })
        assertThat(w.trimmed).isTrue()
        assertThat(w.blocked).isFalse()
        assertThat(w.startCutMs).isEqualTo(100_000L)
        assertThat(w.endCutMs).isEqualTo(100_000L)
        assertThat(SessionTrim.keep(pts, w) { it.wallMs }).hasSize(801)
        // The whole walk (or more) is "untrimmed"; a range with fewer than two fixes is refused.
        assertThat(SessionTrim.window(pts, KeptRange(ms(-5), ms(2_000)), { it.wallMs }, { it.lat }, { it.lon })).isEqualTo(TrimWindow.ALL)
        assertThat(SessionTrim.window(pts, KeptRange(ms(500), ms(500)), { it.wallMs }, { it.lat }, { it.lon }).blocked).isTrue()
        assertThat(SessionTrim.window(pts, KeptRange(ms(2_000), ms(3_000)), { it.wallMs }, { it.lat }, { it.lon }).blocked).isTrue()
    }

    @Test fun aShareTrimUsesTheWalksOwnRangeElseTheRule() {
        val pts = straight(1_000)
        val trim = ShareTrim(TrimSpec(minutes = 5), mapOf(7L to KeptRange(ms(10), ms(990))))
        assertThat(SessionTrim.window(pts, trim, 7L, { it.wallMs }, { it.lat }, { it.lon }).fromMs).isEqualTo(ms(10))
        assertThat(SessionTrim.window(pts, trim, 8L, { it.wallMs }, { it.lat }, { it.lon }).fromMs).isEqualTo(ms(300))
        assertThat(ShareTrim.OFF.isOff).isTrue()
        assertThat(trim.isOff).isFalse()
    }

    private companion object {
        const val T0 = 1_800_000_000_000L
    }
}
