package app.fieldtick.model.coverage

import app.fieldtick.geo.Geo
import app.fieldtick.geo.LocalProjection
import com.google.common.truth.Truth.assertThat
import org.junit.Test

internal fun metresToGeo(lat: Double, lon: Double, xM: Double, yM: Double): GeoPoint =
    LocalProjection(lat, lon).toGeo(LocalProjection.Pt(xM, yM))

/** Axis-aligned rectangle of [wM] x [hM] metres centred on ([lat], [lon]). */
internal fun rect(lat: Double, lon: Double, wM: Double, hM: Double): GeoPolygon = GeoPolygon(
    listOf(
        metresToGeo(lat, lon, -wM / 2, -hM / 2), metresToGeo(lat, lon, wM / 2, -hM / 2),
        metresToGeo(lat, lon, wM / 2, hM / 2), metresToGeo(lat, lon, -wM / 2, hM / 2),
    ),
)

class CoverageGridTest {
    @Test fun packRoundTripsAndFollowsTheGroupContractEncoding() {
        val c = CoverageGrid.pack(123_456, 7_654_321)
        assertThat(CoverageGrid.cellX(c)).isEqualTo(123_456)
        assertThat(CoverageGrid.cellY(c)).isEqualTo(7_654_321)
        assertThat(CoverageGrid.cellZ(c)).isEqualTo(23)
        assertThat(c).isEqualTo((23L shl 56) or (123_456L shl 28) or 7_654_321L)
    }

    @Test fun cellSizeIsAboutThreeMetresAtFiftyNorth() {
        assertThat(CoverageGrid.cellSizeM(50.0)).isWithin(0.05).of(3.07)
        assertThat(CoverageGrid.cellSizeM(0.0)).isWithin(0.05).of(4.78)
    }

    @Test fun centreOfACellMapsBackToTheSameCell() {
        for ((lat, lon) in listOf(50.37 to 12.85, -33.9 to 151.2, 64.1 to -21.9, 0.0 to 0.0, 10.0 to 179.99999)) {
            val c = CoverageGrid.cellOf(lat, lon)
            assertThat(CoverageGrid.cellOf(CoverageGrid.centerOf(c))).isEqualTo(c)
        }
    }

    @Test fun capsuleCoversTheStripAroundTheSegmentAndNothingFarAway() {
        val a = GeoPoint(50.0, 14.0)
        val b = metresToGeo(50.0, 14.0, 30.0, 0.0)
        val cells = HashSet<Long>()
        assertThat(CoverageGrid.stampCapsule(a, b, 2.5, cells)).isTrue()
        assertThat(CoverageGrid.cellOf(metresToGeo(50.0, 14.0, 15.0, 0.0)) in cells).isTrue()
        assertThat(CoverageGrid.cellOf(metresToGeo(50.0, 14.0, 15.0, 0.5)) in cells).isTrue()
        assertThat(CoverageGrid.cellOf(metresToGeo(50.0, 14.0, 15.0, 6.0)) in cells).isFalse()
        assertThat(CoverageGrid.cellOf(metresToGeo(50.0, 14.0, -6.0, 0.0)) in cells).isFalse()
        // 30 m x 5 m of strip over ~9.4 square metres per cell, plus the end caps.
        assertThat(cells.size).isIn(10..45)
    }

    @Test fun aRadiusSmallerThanACellStillMarksTheWalkedCells() {
        val p = GeoPoint(50.0, 14.0)
        val cells = HashSet<Long>()
        CoverageGrid.stampCapsule(p, p, 0.2, cells)
        assertThat(cells).contains(CoverageGrid.cellOf(p))
    }

    @Test fun capsuleAcrossTheAntimeridianIsContiguous() {
        val a = GeoPoint(10.0, 179.9998)
        val b = GeoPoint(10.0, -179.9998)
        val cells = HashSet<Long>()
        assertThat(CoverageGrid.stampCapsule(a, b, 2.0, cells)).isTrue()
        val xs = cells.map { CoverageGrid.cellX(it) }
        // Cells exist on both sides of the wrap, and none in the middle of the map.
        assertThat(xs.any { it > (1 shl 23) - 200 }).isTrue()
        assertThat(xs.any { it < 200 }).isTrue()
        assertThat(xs.none { it in 1000..((1 shl 23) - 1000) }).isTrue()
    }

    @Test fun absurdlyLongSegmentIsRefused() {
        val cells = HashSet<Long>()
        assertThat(CoverageGrid.stampCapsule(GeoPoint(50.0, 14.0), GeoPoint(50.1, 14.1), 2.5, cells)).isFalse()
        assertThat(cells).isEmpty()
    }
}

class CoverageMarkerTest {
    private val lat = 50.0
    private val lon = 14.0

    private fun walk(marker: CoverageMarker, speedMps: Double, seconds: Int, offsetY: Double = 0.0, acc: Float? = 4f, t0: Long = 0): Set<Long> {
        val all = HashSet<Long>()
        for (s in 0..seconds) {
            val p = metresToGeo(lat, lon, speedMps * s, offsetY)
            marker.onFix(t0 + s * 1000L, p.lat, p.lon, acc).forEach(all::add)
        }
        return all
    }

    private fun covered(cells: Set<Long>, xM: Double, yM: Double) = CoverageGrid.cellOf(metresToGeo(lat, lon, xM, yM)) in cells

    @Test fun walkingPaceCoversTheFullFootprintStripWithoutHoles() {
        val cells = walk(CoverageMarker(), 1.4, 60)
        // Along the whole path the line and half a metre to either side is covered (every cell centre is within
        // the 3 m footprint), 7 m is not.
        for (x in listOf(0.0, 10.0, 33.3, 60.0, 84.0)) {
            assertThat(covered(cells, x, 0.0)).isTrue()
            assertThat(covered(cells, x, 0.5)).isTrue()
            assertThat(covered(cells, x, -0.5)).isTrue()
            assertThat(covered(cells, x, 7.0)).isFalse()
        }
    }

    @Test fun walkingFasterNarrowsTheStrip() {
        val walking = walk(CoverageMarker(), 1.4, 40).size
        val jogging = walk(CoverageMarker(), 2.8, 20).size // same ~56 m
        assertThat(jogging).isLessThan(walking)
        assertThat(covered(walk(CoverageMarker(), 2.8, 20), 20.0, 0.0)).isTrue()
    }

    @Test fun drivingCoversNothingExceptTheStartingSpot() {
        val cells = walk(CoverageMarker(), 8.0, 20)
        assertThat(covered(cells, 80.0, 0.0)).isFalse()
        assertThat(covered(cells, 0.0, 0.0)).isTrue() // the first fix has no speed yet
        assertThat(cells.size).isLessThan(40)
    }

    @Test fun speedFactorIsMonotonicAndBounded() {
        val p = CoverageParams()
        assertThat(p.speedFactor(0.0)).isEqualTo(1.0)
        assertThat(p.speedFactor(1.8)).isEqualTo(1.0)
        assertThat(p.speedFactor(3.5)).isEqualTo(0.0)
        var last = 1.0
        var v = 1.8
        while (v < 3.5) {
            val f = p.speedFactor(v)
            assertThat(f).isAtMost(last)
            assertThat(f).isAtLeast(p.minRadiusFraction)
            last = f
            v += 0.1
        }
    }

    @Test fun gpsJitterWhileStandingStillIsNotSpeed() {
        val m = CoverageMarker()
        // 4 m of alternating jitter at 1 Hz would read as 4 m/s between samples, but not over the 5 s window.
        var added = 0
        for (s in 0..30) {
            val p = metresToGeo(lat, lon, if (s % 2 == 0) 0.0 else 3.0, 0.0)
            added += m.onFix(s * 1000L, p.lat, p.lon, 5f).size
        }
        assertThat(added).isAtLeast(3)
        assertThat(m.coveredCount).isEqualTo(added)
    }

    @Test fun inaccurateFixesAreIgnored() {
        val m = CoverageMarker()
        assertThat(m.onFix(0, lat, lon, 40f)).isEmpty()
        assertThat(m.coveredCount).isEqualTo(0)
        assertThat(m.onFix(1000, lat, lon, 5f)).isNotEmpty()
    }

    @Test fun aGapOrAJumpDrawsNothingBetweenTheFixes() {
        val m = CoverageMarker()
        val cells = HashSet<Long>()
        m.onFix(0, lat, lon, 4f).forEach(cells::add)
        val far = metresToGeo(lat, lon, 30.0, 0.0)
        m.onFix(30_000, far.lat, far.lon, 4f).forEach(cells::add) // 30 s later: a gap
        assertThat(covered(cells, 15.0, 0.0)).isFalse()
        assertThat(covered(cells, 30.0, 0.0)).isTrue()
        val jump = metresToGeo(lat, lon, 200.0, 0.0)
        m.onFix(31_000, jump.lat, jump.lon, 4f).forEach(cells::add) // 170 m in 1 s: a glitch
        assertThat(covered(cells, 115.0, 0.0)).isFalse()
    }

    @Test fun cellsAreReportedOnlyOnce() {
        val m = CoverageMarker()
        val first = walk(m, 1.0, 20)
        val second = walk(m, 1.0, 20, t0 = 100_000)
        assertThat(first).isNotEmpty()
        assertThat(second).isEmpty()
    }

    @Test fun sameFixesGiveTheSameCells() {
        assertThat(walk(CoverageMarker(), 1.3, 50)).isEqualTo(walk(CoverageMarker(), 1.3, 50))
    }

    @Test fun footprintRadiusIsConfigurable() {
        val narrow = walk(CoverageMarker(CoverageParams(footprintRadiusM = 1.0)), 1.4, 30)
        val wide = walk(CoverageMarker(CoverageParams(footprintRadiusM = 5.0)), 1.4, 30)
        assertThat(wide.size).isGreaterThan(narrow.size * 2)
        assertThat(covered(wide, 20.0, 2.5)).isTrue()
        assertThat(covered(narrow, 20.0, 5.0)).isFalse()
    }

    @Test fun primingWithHistoryKeepsTheSpeedWithoutMarking() {
        val m = CoverageMarker()
        for (s in 0..4) { val p = metresToGeo(lat, lon, 6.0 * s, 0.0); m.observe(s * 1000L, p.lat, p.lon, 4f) }
        assertThat(m.coveredCount).isEqualTo(0)
        val p = metresToGeo(lat, lon, 30.0, 0.0)
        // 6 m/s history: too fast, so the next fix marks nothing instead of starting a fresh full disc.
        assertThat(m.onFix(5000, p.lat, p.lon, 4f)).isEmpty()
    }

    @Test fun walkAcrossTheAntimeridianIsMarkedOnBothSides() {
        val m = CoverageMarker()
        val all = HashSet<Long>()
        for (s in 0..40) {
            val lonS = Geo.wrapLon(179.9996 + s * 1.4 / 109_500.0)
            m.onFix(s * 1000L, 10.0, lonS, 4f).forEach(all::add)
        }
        assertThat(all.any { CoverageGrid.cellX(it) > (1 shl 22) }).isTrue()
        assertThat(all.any { CoverageGrid.cellX(it) < (1 shl 22) }).isTrue()
        // 56 m of strip, ~4.8 m cells: a few dozen cells, not millions (no wrap-around smear).
        assertThat(all.size).isIn(15..120)
    }
}

class AreaCoverageTest {
    @Test fun percentIsTheFractionOfCellCentresCovered() {
        val poly = rect(50.0, 14.0, 60.0, 40.0)
        val all = AreaCoverage.cellsIn(poly)
        assertThat(all.cells.size).isIn(200..320) // 60 x 40 m / 9.4 m2
        val half = all.cells.filterIndexed { i, _ -> i % 2 == 0 }.toSet()
        val r = AreaCoverage.measure(poly, SetCoverage(half))
        assertThat(r.percent).isWithin(1.0).of(50.0)
        assertThat(AreaCoverage.measure(poly, SetCoverage(all.cells.toSet())).percent).isEqualTo(100.0)
        assertThat(AreaCoverage.measure(poly, SetCoverage(emptySet())).percent).isEqualTo(0.0)
    }

    @Test fun holesAreNotCounted() {
        val outer = rect(50.0, 14.0, 60.0, 60.0).outer
        val hole = rect(50.0, 14.0, 20.0, 20.0).outer
        val full = AreaCoverage.cellsIn(GeoPolygon(outer)).cells.size
        val holed = AreaCoverage.cellsIn(GeoPolygon(outer, listOf(hole))).cells.size
        // 400 of 3600 m2 removed.
        assertThat(holed.toDouble() / full).isWithin(0.03).of(1.0 - 400.0 / 3600.0)
    }

    @Test fun unionOfMembersCountsEveryonesCells() {
        val poly = rect(50.0, 14.0, 40.0, 40.0)
        val cells = AreaCoverage.cellsIn(poly).cells
        val a = SetCoverage(cells.take(cells.size / 2).toSet())
        val b = SetCoverage(cells.drop(cells.size / 4).toSet())
        assertThat(AreaCoverage.measure(poly, UnionCoverage(listOf(a, b))).percent).isEqualTo(100.0)
    }

    @Test fun hugeAreasAreSubSampledAndStillRoughlyRight() {
        val poly = rect(50.0, 14.0, 4_000.0, 4_000.0)
        val r = AreaCoverage.measure(poly, { true }, maxTested = 50_000)
        assertThat(r.sampled).isTrue()
        assertThat(r.totalCells).isIn(30_000..70_000)
        assertThat(r.percent).isEqualTo(100.0)
    }

    @Test fun antimeridianPolygonIsMeasuredWithoutSmear() {
        val poly = rect(10.0, 180.0, 60.0, 60.0)
        val r = AreaCoverage.cellsIn(poly)
        // 60 m x 60 m at 4.8 m cells: about 150 cells.
        assertThat(r.cells.size).isIn(100..220)
    }
}
