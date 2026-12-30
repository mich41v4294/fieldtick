package app.fieldtick.ui.map

import app.fieldtick.geo.Geo
import app.fieldtick.model.coverage.CoverageLookup
import app.fieldtick.model.coverage.GeoPolygon
import app.fieldtick.geo.LocalProjection
import app.fieldtick.model.coverage.SweepMode
import com.google.common.truth.Truth.assertThat
import app.fieldtick.model.terrain.DemGrid
import app.fieldtick.model.terrain.TerrainInfo
import app.fieldtick.model.terrain.TerrainKind
import org.junit.Test
import kotlin.math.cos

class SweepPlanningTest {
    private val proj = LocalProjection(50.0, 14.0)
    private val area = GeoPolygon(
        listOf(Pt(-50.0, -20.0), Pt(50.0, -20.0), Pt(50.0, 20.0), Pt(-50.0, 20.0)).map { proj.toGeo(it) },
    )
    private fun Pt(x: Double, y: Double) = LocalProjection.Pt(x, y)
    private val none = TerrainLoad(null, null)

    @Test fun aCoarseModelOnASmallAreaIsFlaggedForContoursOnly() {
        val coarse = TerrainInfo("aws-terrarium", "Coarse", 30.0, TerrainKind.COARSE, "")
        val national = TerrainInfo("cz-dmr5g", "DMR 5G", 2.0, TerrainKind.NATIONAL, "")
        assertThat(coarseForContours(coarse, SweepMode.FOLLOW_CONTOURS, 63_000.0)).isTrue()
        assertThat(coarseForContours(coarse, SweepMode.STRAIGHT, 63_000.0)).isFalse()
        assertThat(coarseForContours(coarse, SweepMode.FOLLOW_CONTOURS, 400_000.0)).isFalse()
        assertThat(coarseForContours(national, SweepMode.FOLLOW_CONTOURS, 63_000.0)).isFalse()
        assertThat(coarseForContours(null, SweepMode.FOLLOW_CONTOURS, 63_000.0)).isFalse()
    }

    @Test fun defaultSpacingComesFromTheDetectorReach() {
        assertThat(SweepPlanning.defaultSpacing(3f)).isEqualTo(4f)
        assertThat(SweepPlanning.defaultSpacing(6f)).isEqualTo(8f)
        assertThat(SweepPlanning.defaultSpacing(0.5f)).isEqualTo(1f)
        assertThat(SweepPlanning.defaultSpacing(30f)).isEqualTo(20f)
    }

    @Test fun withoutElevationStraightWorksAndOtherStylesExplainWhy() {
        val c = SweepPlanning.compute(area, PlanOptions(spacingM = 4f), none, null, inOuting = false, covered = null)
        val plan = c.preview!!.plan
        assertThat(plan.lines).hasSize(10)
        assertThat(c.preview!!.minutes).isAtLeast(1)
        val byMode = c.choices.associateBy { it.mode }
        assertThat(byMode.getValue(SweepMode.STRAIGHT).available).isTrue()
        assertThat(byMode.getValue(SweepMode.AUTO).lines).isEqualTo(10)
        for (m in listOf(SweepMode.ALONG_SLOPE, SweepMode.FOLLOW_CONTOURS)) {
            assertThat(byMode.getValue(m).available).isFalse()
            assertThat(byMode.getValue(m).reason).isEqualTo(ModeReason.NO_ELEVATION)
        }
    }

    @Test fun anUnavailableChosenModeFallsBackToAutomatic() {
        val c = SweepPlanning.compute(area, PlanOptions(mode = SweepMode.FOLLOW_CONTOURS, spacingM = 4f), none, null, false, null)
        assertThat(c.preview).isNotNull()
        assertThat(c.preview!!.plan.mode).isEqualTo(SweepMode.STRAIGHT)
    }

    @Test fun inAnOutingSpacingAndDirectionAreWholeNumbers() {
        val c = SweepPlanning.compute(area, PlanOptions(spacingM = 4.4f, bearingDeg = 33.6f), none, null, inOuting = true, covered = null)
        assertThat(c.preview!!.plan.spacingM).isEqualTo(4.0)
        assertThat(c.preview!!.plan.bearingDeg).isEqualTo(34.0)
    }

    @Test fun manualDirectionIsUsed() {
        val c = SweepPlanning.compute(area, PlanOptions(spacingM = 5f, bearingDeg = 0f), none, null, false, null)
        assertThat(c.preview!!.plan.bearingDeg).isEqualTo(0.0)
        assertThat(c.preview!!.plan.lines).hasSize(20)
    }

    @Test fun alreadyCoveredLinesAreCountedButNeverRemoved() {
        val all = SweepPlanning.compute(area, PlanOptions(spacingM = 4f), none, null, false, CoverageLookup { true }).preview!!
        val nothing = SweepPlanning.compute(area, PlanOptions(spacingM = 4f), none, null, false, CoverageLookup { false }).preview!!
        assertThat(all.coveredLines).isEqualTo(10)
        assertThat(nothing.coveredLines).isEqualTo(0)
        // Line indices stay equal for every phone: the plan is the same either way.
        assertThat(all.plan.lines.map { it.index }).isEqualTo(nothing.plan.lines.map { it.index })
    }

    @Test fun tooSmallSpacingReportsAFailureNotAPlan() {
        val c = SweepPlanning.compute(area, PlanOptions(spacingM = 0.1f), none, null, false, null)
        assertThat(c.preview).isNull()
        assertThat(c.failure).isNotNull()
    }

    @Test fun minutesAreRoundedForSpeech() {
        assertThat(SweepPlanning.roundMinutes(7)).isEqualTo(7)
        assertThat(SweepPlanning.roundMinutes(42)).isEqualTo(40)
        assertThat(SweepPlanning.roundMinutes(43)).isEqualTo(45)
    }

    /** A plane rising to the north at [slopeDeg] degrees, 2 m cells, around the area. */
    private fun plane(slopeDeg: Double): TerrainLoad {
        val cell = 2.0
        val rows = 100; val cols = 100
        val dLat = cell / Geo.METERS_PER_DEG_LAT
        val dLon = cell / (Geo.METERS_PER_DEG_LAT * cos(Math.toRadians(50.0)))
        val south = proj.lat(-rows * cell / 2); val west = proj.lon(-cols * cell / 2)
        val rise = Math.tan(Math.toRadians(slopeDeg))
        val z = FloatArray(rows * cols) { i -> val r = i / cols; ((rows - r - 0.5) * cell * rise).toFloat() }
        return TerrainLoad(DemGrid(south, west, dLat, dLon, rows, cols, z), TerrainInfo("test", "Test DEM", 2.0, TerrainKind.NATIONAL, "credit"), savedOnDevice = true)
    }

    @Test fun steepGroundReportsItsMeanSlopeAndOpensEveryStyle() {
        val c = SweepPlanning.compute(area, PlanOptions(spacingM = 4f), plane(20.0), null, inOuting = false, covered = null)
        assertThat(c.meanSlopeDeg).isWithin(1.5).of(20.0)
        assertThat(c.choices.all { it.available }).isTrue()
        // Automatic picks a slope-following style, not plain straight lines.
        assertThat(c.preview!!.plan.mode).isNotEqualTo(SweepMode.STRAIGHT)
    }

    @Test fun gentleGroundStaysStraightWithAutomatic() {
        val c = SweepPlanning.compute(area, PlanOptions(spacingM = 4f), plane(3.0), null, false, null)
        assertThat(c.meanSlopeDeg).isLessThan(8.0)
        assertThat(c.preview!!.plan.mode).isEqualTo(SweepMode.STRAIGHT)
    }

    @Test fun withoutElevationThereIsNoSlope() {
        assertThat(SweepPlanning.compute(area, PlanOptions(), none, null, false, null).meanSlopeDeg).isNull()
    }

    @Test fun inAnOutingAStyleWhoseLinesDoNotFitTheSharedPlanSaysSoAndCannotStart() {
        val steep = plane(20.0)
        val roomy = SweepPlanning.compute(area, PlanOptions(spacingM = 4f), steep, null, inOuting = true, covered = null, sharedLineBudget = 3_500)
        assertThat(roomy.choices.none { it.reason == ModeReason.TOO_BIG_FOR_GROUP }).isTrue()
        assertThat(roomy.preview!!.tooBigForGroup).isFalse()
        val tight = SweepPlanning.compute(area, PlanOptions(spacingM = 4f), steep, null, inOuting = true, covered = null, sharedLineBudget = 8)
        val byMode = tight.choices.associateBy { it.mode }
        assertThat(byMode.getValue(SweepMode.FOLLOW_CONTOURS).reason).isEqualTo(ModeReason.TOO_BIG_FOR_GROUP)
        assertThat(byMode.getValue(SweepMode.FOLLOW_CONTOURS).available).isFalse()
        // Plain straight lines are regenerated on the other phones, so they never hit the limit.
        assertThat(byMode.getValue(SweepMode.STRAIGHT).available).isTrue()
        // Automatic resolves to a style that does not fit: the preview carries the flag and the card disables Start.
        assertThat(tight.preview!!.tooBigForGroup).isTrue()
        // Alone there is no limit.
        assertThat(SweepPlanning.compute(area, PlanOptions(spacingM = 4f), steep, null, false, null, sharedLineBudget = 8).preview!!.tooBigForGroup).isFalse()
    }

    // ---- the manual direction: used by straight lines only

    @Test fun manualDirectionIsIgnoredWhenAutomaticPicksTerrainFollowingLines() {
        val steep = plane(20.0)
        val a = SweepPlanning.compute(area, PlanOptions(spacingM = 4f), steep, null, false, null).preview!!.plan
        val b = SweepPlanning.compute(area, PlanOptions(spacingM = 4f, bearingDeg = 0f), steep, null, false, null).preview!!.plan
        assertThat(a.mode).isNotEqualTo(SweepMode.STRAIGHT)
        assertThat(b.mode).isEqualTo(a.mode)
        assertThat(b.bearingDeg).isEqualTo(a.bearingDeg)
        assertThat(b.lines.size).isEqualTo(a.lines.size)
        for (m in listOf(SweepMode.ALONG_SLOPE, SweepMode.FOLLOW_CONTOURS)) {
            val x = SweepPlanning.compute(area, PlanOptions(mode = m, spacingM = 4f), steep, null, false, null).preview!!.plan
            val y = SweepPlanning.compute(area, PlanOptions(mode = m, spacingM = 4f, bearingDeg = 0f), steep, null, false, null).preview!!.plan
            assertThat(y.bearingDeg).isEqualTo(x.bearingDeg)
        }
    }

    @Test fun manualDirectionIsUsedInStraightModeAndWhenAutomaticResolvesToStraight() {
        val steep = plane(20.0)
        val straight = SweepPlanning.compute(area, PlanOptions(mode = SweepMode.STRAIGHT, spacingM = 5f, bearingDeg = 0f), steep, null, false, null).preview!!.plan
        assertThat(straight.bearingDeg).isEqualTo(0.0)
        val flat = SweepPlanning.compute(area, PlanOptions(spacingM = 5f, bearingDeg = 0f), plane(3.0), null, false, null).preview!!.plan
        assertThat(flat.mode).isEqualTo(SweepMode.STRAIGHT)
        assertThat(flat.bearingDeg).isEqualTo(0.0)
    }

    @Test fun theDirectionControlIsEnabledExactlyWhereThePlannerUsesIt() {
        assertThat(directionApplies(SweepMode.STRAIGHT, SweepMode.STRAIGHT)).isTrue()
        assertThat(directionApplies(SweepMode.AUTO, SweepMode.STRAIGHT)).isTrue()
        assertThat(directionApplies(SweepMode.AUTO, SweepMode.FOLLOW_CONTOURS)).isFalse()
        assertThat(directionApplies(SweepMode.AUTO, SweepMode.ALONG_SLOPE)).isFalse()
        assertThat(directionApplies(SweepMode.ALONG_SLOPE, SweepMode.ALONG_SLOPE)).isFalse()
        assertThat(directionApplies(SweepMode.FOLLOW_CONTOURS, SweepMode.FOLLOW_CONTOURS)).isFalse()
        assertThat(directionApplies(SweepMode.AUTO, null)).isTrue()
        assertThat(directionApplies(SweepMode.FOLLOW_CONTOURS, null)).isFalse()
    }
}
