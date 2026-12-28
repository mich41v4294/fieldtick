package app.fieldtick.sessions.playback

import app.fieldtick.data.db.ChartPoint
import app.fieldtick.data.db.SamplePoint
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.DoseRateUnit
import app.fieldtick.model.profile.ElevationSource
import app.fieldtick.model.profile.ProfilePoint
import app.fieldtick.model.profile.TrackProfile
import app.fieldtick.sessions.model.TimelineEvent
import app.fieldtick.sessions.model.TimelineKind
import app.fieldtick.sessions.fixtures.FakeData
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.time.ZoneOffset
import java.util.Locale

class PlaybackTrackTest {
    private fun sample(t: Long, lat: Double? = 50.0, lon: Double? = 12.0, dose: Double = 0.1, cps: Double = 8.0, alt: Double? = null) =
        SamplePoint(sessionId = 1, wallMs = t, elapsedMs = t, cps = cps, cpsErrPct = 5.0, doseRateMicroSvH = dose, lat = lat, lon = lon, altitudeM = alt)

    /** A 1 Hz walk east at 1.5 m/s: sample i is at t = i s, distance 1.5 i m. */
    private fun walk(n: Int): Pair<List<SamplePoint>, DoubleArray> =
        List(n) { sample(it * 1000L, lon = 12.0 + it * 0.00002, dose = 0.1 + it * 0.01) } to DoubleArray(n) { it * 1.5 }

    @Test fun nearestIndexHandlesEdgesTiesAndEmpty() {
        val t = longArrayOf(1000, 2000, 4000)
        assertThat(PlaybackMath.nearestIndex(t, -5)).isEqualTo(0)
        assertThat(PlaybackMath.nearestIndex(t, 9_999)).isEqualTo(2)
        assertThat(PlaybackMath.nearestIndex(t, 2000)).isEqualTo(1)
        assertThat(PlaybackMath.nearestIndex(t, 2400)).isEqualTo(1)
        assertThat(PlaybackMath.nearestIndex(t, 3200)).isEqualTo(2)
        assertThat(PlaybackMath.nearestIndex(t, 3000)).isEqualTo(1) // tie: the earlier sample
        assertThat(PlaybackMath.nearestIndex(LongArray(0), 5)).isEqualTo(-1)
        assertThat(PlaybackMath.nearestIndex(longArrayOf(7), 1_000_000)).isEqualTo(0)
    }

    @Test fun fractionAndTimeAreInverseAndClamped() {
        assertThat(PlaybackMath.fraction(150, 100, 200)).isEqualTo(0.5f)
        assertThat(PlaybackMath.fraction(50, 100, 200)).isEqualTo(0f)
        assertThat(PlaybackMath.fraction(500, 100, 200)).isEqualTo(1f)
        assertThat(PlaybackMath.fraction(5, 100, 100)).isEqualTo(0f)
        assertThat(PlaybackMath.timeAt(0.25f, 1000, 5000)).isEqualTo(2000)
        assertThat(PlaybackMath.timeAt(2f, 1000, 5000)).isEqualTo(5000)
        assertThat(PlaybackMath.timeAt(0.7f, 9, 9)).isEqualTo(9)
    }

    @Test fun advanceScalesByFactorAndStopsAtTheEnd() {
        // 16 ms of real time at 60x is 960 ms of session time.
        assertThat(PlaybackMath.advance(0, 16_000_000, 60.0, 10_000)).isEqualTo(960)
        assertThat(PlaybackMath.advance(9_900, 16_000_000, 60.0, 10_000)).isEqualTo(10_000)
        assertThat(PlaybackSpeed.X10.factor(3_600_000)).isEqualTo(10.0)
        // A 15 minute walk in 30 s is 30x; a 30 s walk is 1x.
        assertThat(PlaybackSpeed.FIT_30S.factor(900_000)).isEqualTo(30.0)
        assertThat(PlaybackSpeed.FIT_30S.factor(30_000)).isEqualTo(1.0)
        assertThat(PlaybackSpeed.FIT_30S.factor(0)).isGreaterThan(0.0)
    }

    @Test fun oneSecondAtOneTimesIsOneSecondOfSessionTimeAt60Hz() {
        // Truncating each 16.67 ms frame to 16 ms played a 1x walk 4 % slow (960 ms per real second).
        var cursor = 0L
        var carry = 0.0
        repeat(60) {
            val (ms, rest) = PlaybackMath.step(16_666_667L, 1.0, carry)
            cursor += ms
            carry = rest
        }
        assertThat(cursor).isAtLeast(999L)
        assertThat(cursor).isAtMost(1_000L)
    }

    @Test fun buildKeepsOnlySamplesWithAFixAndMapsTimeToPosition() {
        val samples = listOf(
            sample(0, lat = null, lon = null),
            sample(1000, lon = 12.0),
            sample(2000, lat = 95.0), // out of range
            sample(3000, lon = 12.001),
            sample(4000, lat = Double.NaN),
            sample(5000, lon = 12.002),
        )
        val track = PlaybackTrack.build(samples, DoubleArray(6) { it * 10.0 })!!
        assertThat(track.size).isEqualTo(3)
        assertThat(track.timesMs.toList()).containsExactly(1000L, 3000L, 5000L).inOrder()
        val r = track.reading(track.nearestIndex(3200))
        assertThat(r.timeMs).isEqualTo(3000)
        assertThat(r.lon).isWithin(1e-9).of(12.001)
        assertThat(r.hasPosition).isTrue()
        assertThat(PlaybackTrack.build(listOf(sample(0, null, null)), DoubleArray(1))).isNull()
        assertThat(PlaybackTrack.build(emptyList(), DoubleArray(0))).isNull()
    }

    @Test fun buildSortsAndDropsDuplicateInstants() {
        val samples = listOf(sample(3000, dose = 3.0), sample(1000, dose = 1.0), sample(1000, dose = 9.0), sample(2000, dose = 2.0))
        val track = PlaybackTrack.build(samples, doubleArrayOf(30.0, 10.0, 10.0, 20.0))!!
        assertThat(track.timesMs.toList()).containsExactly(1000L, 2000L, 3000L).inOrder()
        assertThat(track.distanceM.toList()).containsExactly(10.0, 20.0, 30.0).inOrder()
        assertThat(track.doseMicroSvH[0]).isEqualTo(1.0)
    }

    @Test fun distanceNeverDecreasesAndSpeedIsSmoothedOverSeconds() {
        val (samples, dist) = walk(60)
        dist[20] = 5.0 // a gated-out outlier that would make the distance go backwards
        val track = PlaybackTrack.build(samples, dist)!!
        for (i in 1 until track.size) assertThat(track.distanceM[i]).isAtLeast(track.distanceM[i - 1])
        // Away from the outlier the speed is the walking speed, 1.5 m/s.
        assertThat(track.speedMps[50]).isWithin(0.05).of(1.5)
        assertThat(track.speedMps[0]).isEqualTo(track.speedMps[1])
    }

    @Test fun speedIsUnknownAcrossARecordingGap() {
        val t = longArrayOf(0, 1000, 2000, 200_000, 201_000)
        val d = doubleArrayOf(0.0, 1.0, 2.0, 2.0, 3.0)
        val speeds = PlaybackTrack.speeds(t, d)
        assertThat(speeds[3].isNaN()).isTrue()
        assertThat(speeds[2]).isWithin(0.01).of(1.0)
    }

    @Test fun elevationPrefersTheProfileThenAltitudeThenNothing() {
        val (samples, dist) = walk(11)
        assertThat(PlaybackTrack.build(samples, dist)!!.elevationM[3].isNaN()).isTrue()
        val withAlt = samples.map { it.copy(altitudeM = 300.0 + it.wallMs / 1000.0) }
        assertThat(PlaybackTrack.build(withAlt, dist)!!.elevationM[3]).isEqualTo(303.0)
        val profile = TrackProfile(
            points = listOf(
                ProfilePoint(0, 0.0, 100.0, 0.1, 50.0, 12.0),
                ProfilePoint(10_000, 15.0, 120.0, 0.1, 50.0, 12.0),
            ),
            source = ElevationSource.GNSS, ascentM = 20.0, descentM = 0.0, minElevationM = 100.0, maxElevationM = 120.0,
            totalDistanceM = 15.0, maxDoseIndex = 0,
        )
        val el = PlaybackTrack.build(withAlt, dist, profile)!!.elevationM
        assertThat(el[5]).isWithin(1e-9).of(110.0) // interpolated, not the raw altitude
        assertThat(el[10]).isWithin(1e-9).of(120.0)
    }

    @Test fun indexFallsBackToTheChartWithoutATrack() {
        val index = PlaybackIndex.of(null, FakeData.chart)
        val mid = FakeData.chart[10].wallMs + 4_000
        val r = index.readingAt(mid)!!
        assertThat(r.timeMs).isEqualTo(FakeData.chart[10].wallMs)
        assertThat(r.doseMicroSvH).isEqualTo(FakeData.chart[10].doseAvg)
        assertThat(r.hasPosition).isFalse()
        assertThat(index.positionAt(mid)).isNull()
        assertThat(index.firstMs).isEqualTo(FakeData.chart.first().wallMs)
        assertThat(PlaybackIndex.EMPTY.readingAt(0)).isNull()
        assertThat(PlaybackIndex.EMPTY.isEmpty).isTrue()
    }

    @Test fun indexPrefersTheTrackAndFindsTheNearestSampleToAMapPoint() {
        val (samples, dist) = walk(30)
        val track = PlaybackTrack.build(samples, dist)!!
        val chart = listOf(ChartPoint(0, 0, 1.0, 1.0, 1.0, 9.9, 9.9, 9.9, 30))
        val index = PlaybackIndex.of(track, chart)
        assertThat(index.readingAt(10_000)!!.doseMicroSvH).isWithin(1e-9).of(0.2) // the track's sample, not the chart bucket
        val target = track.reading(17)
        assertThat(index.timeNearestTo(target.lat + 1e-7, target.lon - 1e-7)).isEqualTo(17_000L)
        assertThat(PlaybackIndex.of(null, chart).timeNearestTo(50.0, 12.0)).isNull()
        assertThat(index.firstMs).isEqualTo(0L)
        assertThat(index.lastMs).isEqualTo(29_000L)
    }

    @Test fun insideAGpsGapTheReadoutComesFromTheChartNotTheLastFix() {
        // 0-10 s with GPS, then 10 minutes without a fix (an adit), then GPS again from 600 s.
        val samples = List(11) { sample(it * 1000L, dose = 0.1) } + List(11) { sample(600_000L + it * 1000L, dose = 0.1) }
        val track = PlaybackTrack.build(samples, DoubleArray(samples.size) { it * 1.5 })!!
        // The chart has every reading: hot in the middle of the gap.
        val chart = (0..61).map { i ->
            val dose = if (i in 25..35) 5.0 else 0.1
            ChartPoint(i.toLong(), i * 10_000L, 8.0, 8.0, 8.0, dose, dose, dose, 10)
        }
        val index = PlaybackIndex.of(track, chart)
        val r = index.readingAt(300_000L)!!
        assertThat(r.doseMicroSvH).isEqualTo(5.0)
        assertThat(r.timeMs).isEqualTo(300_000L)
        assertThat(r.hasPosition).isFalse()
        // The map marker still has somewhere to be: the nearest fix (never NaN for MapLibre).
        assertThat(index.positionAt(300_000L)!!.hasPosition).isTrue()
        // Next to a fix the track still wins (its per-sample reading and position).
        assertThat(index.readingAt(10_400L)!!.hasPosition).isTrue()
        assertThat(index.readingAt(25_000L)!!.timeMs).isEqualTo(10_000L)
    }

    @Test fun scrubbingAHugeTrackIsAnIndexLookup() {
        val n = 120_000
        val samples = List(n) { sample(it * 1000L, lon = 12.0 + it * 1e-6) }
        val track = PlaybackTrack.build(samples, DoubleArray(n) { it * 0.1 })!!
        assertThat(track.size).isEqualTo(n)
        val started = System.nanoTime()
        var sum = 0L
        repeat(200_000) { sum += track.nearestIndex(it * 600L) }
        val ms = (System.nanoTime() - started) / 1_000_000
        assertThat(sum).isGreaterThan(0L)
        assertThat(ms).isLessThan(1_000L) // 200k lookups: far below one frame each
    }

    // ---- event ticks --------------------------------------------------------------------------

    private fun event(id: Long, t: Long, kind: TimelineKind, level: AlarmLevel = AlarmLevel.NONE, findId: Long? = null) =
        TimelineEvent(id, t, kind, level, findId = findId)

    @Test fun ticksAreAlarmsAndFindsSortedDedupedAndInRange() {
        val events = listOf(
            event(1, 5_000, TimelineKind.ALARM, AlarmLevel.WARNING),
            event(2, 3_000, TimelineKind.FIND, findId = 101),
            event(3, 4_000, TimelineKind.CONNECTED),
            event(4, 9_000, TimelineKind.HOTSPOT, AlarmLevel.NOTICE),
            event(5, 99_000, TimelineKind.ALARM, AlarmLevel.DANGER), // after the walk
            event(6, 6_000, TimelineKind.NOTE),
        )
        val finds = listOf(FakeData.findJachymov.copy(id = 101, wallMs = 3_000), FakeData.findQuarry.copy(id = 104, wallMs = 7_000))
        val ticks = PlaybackTicks.build(events, finds, 0, 10_000)
        assertThat(ticks.map { it.timeMs }).containsExactly(3_000L, 5_000L, 7_000L, 9_000L).inOrder()
        assertThat(ticks.map { it.kind }).containsExactly(
            PlaybackTickKind.FIND, PlaybackTickKind.ALARM, PlaybackTickKind.FIND, PlaybackTickKind.ALARM,
        ).inOrder()
        assertThat(ticks[1].level).isEqualTo(AlarmLevel.WARNING)
        assertThat(ticks.count { it.findId == 101L }).isEqualTo(1)
    }

    @Test fun steppingAndNearestTick() {
        val ticks = listOf(
            PlaybackTick(1_000, PlaybackTickKind.FIND), PlaybackTick(5_000, PlaybackTickKind.ALARM), PlaybackTick(9_000, PlaybackTickKind.FIND),
        )
        assertThat(PlaybackTicks.step(ticks, 1_000, forward = true)!!.timeMs).isEqualTo(5_000)
        assertThat(PlaybackTicks.step(ticks, 9_000, forward = true)).isNull()
        assertThat(PlaybackTicks.step(ticks, 5_000, forward = false)!!.timeMs).isEqualTo(1_000)
        assertThat(PlaybackTicks.step(ticks, 1_000, forward = false)).isNull()
        assertThat(PlaybackTicks.nearest(ticks, 5_300, 500)!!.timeMs).isEqualTo(5_000)
        assertThat(PlaybackTicks.nearest(ticks, 7_000, 500)).isNull()
    }

    @Test fun closeTicksMergeIntoOneClusterWithACountAndTapStepsThroughIt() {
        val ticks = listOf(
            PlaybackTick(1_000, PlaybackTickKind.FIND),
            PlaybackTick(50_000, PlaybackTickKind.ALARM, AlarmLevel.NOTICE),
            PlaybackTick(52_000, PlaybackTickKind.FIND),
            PlaybackTick(54_000, PlaybackTickKind.ALARM, AlarmLevel.WARNING),
            PlaybackTick(99_000, PlaybackTickKind.FIND),
        )
        // 100 s over 1000 px: 10 px per second, 240 px minimum gap = 24 s.
        val clusters = PlaybackTicks.cluster(ticks, 0, 100_000, 1000f, 240f)
        assertThat(clusters.map { it.count }).containsExactly(1, 3, 1).inOrder()
        val merged = clusters[1]
        assertThat(merged.hasAlarm).isTrue()
        assertThat(merged.worstLevel).isEqualTo(AlarmLevel.WARNING)
        assertThat(merged.tapTarget(null).timeMs).isEqualTo(50_000)
        assertThat(merged.tapTarget(50_000).timeMs).isEqualTo(52_000)
        assertThat(merged.tapTarget(52_000).timeMs).isEqualTo(54_000)
        assertThat(merged.tapTarget(54_000).timeMs).isEqualTo(50_000) // wraps
        // Wide enough: nothing merges.
        assertThat(PlaybackTicks.cluster(ticks, 0, 100_000, 100_000f, 240f).map { it.count }).containsExactly(1, 1, 1, 1, 1)
        assertThat(PlaybackTicks.cluster(emptyList(), 0, 1, 100f, 10f)).isEmpty()
    }

    @Test fun rawAltitudeIsIgnoredWhenTheScreenHasNoProfile() {
        val (samples, dist) = walk(11)
        val withAlt = samples.map { it.copy(altitudeM = 300.0) }
        assertThat(PlaybackTrack.build(withAlt, dist, null, rawAltitude = false)!!.elevationM[3].isNaN()).isTrue()
        assertThat(PlaybackTrack.build(withAlt, dist, null, rawAltitude = true)!!.elevationM[3]).isEqualTo(300.0)
    }

    // ---- state holder -------------------------------------------------------------------------

    private fun playback(ticks: List<PlaybackTick> = emptyList()): SessionPlayback {
        val (samples, dist) = walk(101)
        val data = PlaybackData(PlaybackIndex.of(PlaybackTrack.build(samples, dist), emptyList()), ticks, 0, 100_000)
        return SessionPlayback(null, PlaybackSpeed.X10).also { it.data = data }
    }

    @Test fun seekClampsPausesAndKeepsTheMapInStepWhenNotPlaying() {
        val p = playback()
        assertThat(p.hasCursor).isFalse()
        assertThat(p.selection).isNull()
        p.seek(250_000)
        assertThat(p.cursorMs).isEqualTo(100_000)
        p.seek(-5)
        assertThat(p.cursorMs).isEqualTo(0)
        assertThat(p.mapCursorMs).isEqualTo(0)
        p.seek(40_000)
        assertThat(p.selection!!.timeMs).isEqualTo(40_000)
        assertThat(p.reading!!.distanceM).isWithin(1e-9).of(60.0)
        p.seek(null)
        assertThat(p.cursorMs).isNull()
        assertThat(p.mapSelection).isNull()
    }

    @Test fun playStartsFromTheBeginningAtTheEndAndASeekPauses() {
        val p = playback()
        p.togglePlay()
        assertThat(p.playing).isTrue()
        assertThat(p.cursorMs).isEqualTo(0)
        p.seek(30_000)
        assertThat(p.playing).isFalse()
        p.seek(100_000)
        p.togglePlay()
        assertThat(p.cursorMs).isEqualTo(0)
        assertThat(p.playing).isTrue()
        p.togglePlay()
        assertThat(p.playing).isFalse()
        assertThat(PlaybackData.EMPTY.isUsable).isFalse()
        val empty = SessionPlayback(null, PlaybackSpeed.X1)
        empty.togglePlay()
        assertThat(empty.playing).isFalse()
    }

    @Test fun eventStepsJumpAndKeepPlaying() {
        val p = playback(listOf(PlaybackTick(20_000, PlaybackTickKind.FIND), PlaybackTick(60_000, PlaybackTickKind.ALARM, AlarmLevel.WARNING)))
        assertThat(p.stepEvent(forward = true)).isTrue()
        assertThat(p.cursorMs).isEqualTo(20_000)
        assertThat(p.stepEvent(forward = true)).isTrue()
        assertThat(p.cursorMs).isEqualTo(60_000)
        assertThat(p.stepEvent(forward = true)).isFalse()
        assertThat(p.stepEvent(forward = false)).isTrue()
        assertThat(p.cursorMs).isEqualTo(20_000)
        p.togglePlay()
        p.jumpTo(60_000)
        assertThat(p.playing).isTrue()
        assertThat(p.cursorMs).isEqualTo(60_000)
    }

    @Test fun saverRestoresCursorAndSpeedButNotPlayback() {
        val p = playback()
        p.seek(12_345)
        p.chooseSpeed(PlaybackSpeed.X60)
        p.togglePlay()
        val saved = SessionPlayback.Saver.run { androidx.compose.runtime.saveable.SaverScope { true }.save(p) }!!
        val restored = SessionPlayback.Saver.restore(saved)!!
        assertThat(restored.cursorMs).isEqualTo(12_345)
        assertThat(restored.speed).isEqualTo(PlaybackSpeed.X60)
        assertThat(restored.playing).isFalse()
        val none = SessionPlayback.Saver.restore(SessionPlayback.Saver.run { androidx.compose.runtime.saveable.SaverScope { true }.save(SessionPlayback(null, PlaybackSpeed.X1)) }!!)!!
        assertThat(none.cursorMs).isNull()
    }

    // ---- readout text -------------------------------------------------------------------------

    private val labels = ReadoutLabels("Time", "Dose rate", "Count rate", "Speed", "Elevation", "From start", "not recorded")

    @Test fun readoutShowsNotRecordedElevationAndSpeaksOnlyWhatIsKnown() {
        val r = PlaybackReading(timeMs = 0, doseMicroSvH = 0.234, cps = 18.2, speedMps = Double.NaN, elevationM = Double.NaN, distanceM = 1234.0)
        val cells = ReadoutText.cells(r, labels, Locale.US, ZoneOffset.UTC, DoseRateUnit.MICRO_SV_H)
        assertThat(cells.first { it.label == "Elevation" }.value).isEqualTo("not recorded")
        assertThat(cells.first { it.label == "Speed" }.value).isEqualTo("—")
        assertThat(cells.first { it.label == "From start" }.value).isEqualTo("1.2\u00a0km")
        assertThat(cells.first { it.label == "Dose rate" }.isDose).isTrue()
        val spoken = ReadoutText.spoken(r, labels, Locale.US, ZoneOffset.UTC, DoseRateUnit.MICRO_SV_H)
        assertThat(spoken).doesNotContain("—")
        assertThat(spoken).contains("Elevation not recorded")
        assertThat(spoken).contains("Dose rate 0.23")
        assertThat(spoken).doesNotContain("Speed")
    }

    @Test fun minGapGrowsWithTheMeasuredBadge() {
        assertThat(PlaybackTicks.minGapPx(48f, 20f)).isEqualTo(48f)
        assertThat(PlaybackTicks.minGapPx(48f, 70f)).isEqualTo(72f)
        // A wider badge (bigger font) merges ticks that a 24 dp gap would have kept apart.
        val ticks = (0..9).map { PlaybackTick(it * 1000L, PlaybackTickKind.ALARM) }
        val narrow = PlaybackTicks.cluster(ticks, 0, 10_000, 1000f, PlaybackTicks.minGapPx(48f, 20f))
        val wide = PlaybackTicks.cluster(ticks, 0, 10_000, 1000f, PlaybackTicks.minGapPx(48f, 160f))
        assertThat(wide.size).isAtMost(narrow.size)
        for (i in 1 until wide.size) {
            assertThat(wide[i].timeMs - wide[i - 1].timeMs).isAtLeast(1L)
        }
    }

    @Test fun badgesStayInsideTheTrack() {
        assertThat(PlaybackTicks.clampCentre(2f, 40f, 300f)).isEqualTo(20f)
        assertThat(PlaybackTicks.clampCentre(299f, 40f, 300f)).isEqualTo(280f)
        assertThat(PlaybackTicks.clampCentre(150f, 40f, 300f)).isEqualTo(150f)
        assertThat(PlaybackTicks.clampCentre(0f, 0f, 300f)).isEqualTo(0f)
        assertThat(PlaybackTicks.clampCentre(5f, 40f, 30f)).isEqualTo(15f)
    }
}
