package app.fieldtick.map

import app.fieldtick.model.coverage.CoverageGrid
import app.fieldtick.model.coverage.GeoPoint
import app.fieldtick.model.coverage.GeoPolygon
import app.fieldtick.model.coverage.LocalProjection
import app.fieldtick.model.coverage.SweepPlanner
import app.fieldtick.model.coverage.SweepResult
import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test

class CoverageGeoJsonTest {
    private fun features(json: String): JsonArray = Json.parseToJsonElement(json).jsonObject.getValue("features").jsonArray
    private fun JsonArray.length() = size
    private fun JsonArray.obj(i: Int): JsonObject = get(i).jsonObject
    private fun JsonObject.props(): JsonObject = getValue("properties").jsonObject
    private fun JsonObject.coords(): JsonArray = getValue("geometry").jsonObject.getValue("coordinates").jsonArray

    @Test fun neighbouringCellsOfARowBecomeOnePolygon() {
        val row = (100..119).map { CoverageGrid.pack(it, 500) }.toLongArray()
        val other = longArrayOf(CoverageGrid.pack(100, 502), CoverageGrid.pack(101, 502), CoverageGrid.pack(105, 502))
        val json = CoverageGeoJson.cells(listOf(CoverageCellSet(row + other, 0xFF1565C0.toInt())))
        // One run of 20 cells, one run of 2, one single cell.
        assertThat(features(json).length()).isEqualTo(3)
        val first = features(json).obj(0).props()
        assertThat(first.getValue(CoverageGeoJson.P_COLOR).jsonPrimitive.content).isEqualTo("#1565C0")
    }

    @Test fun aRunSpansExactlyItsCells() {
        val cells = longArrayOf(CoverageGrid.pack(1000, 2000), CoverageGrid.pack(1001, 2000), CoverageGrid.pack(1002, 2000))
        val ring = features(CoverageGeoJson.cells(listOf(CoverageCellSet(cells, 0)))).obj(0).coords()[0].jsonArray
        val west = ring[0].jsonArray[0].jsonPrimitive.content.toDouble()
        val east = ring[1].jsonArray[0].jsonPrimitive.content.toDouble()
        assertThat(west).isWithin(1e-6).of(CoverageGrid.lonOfTileX(1000.0))
        assertThat(east).isWithin(1e-6).of(CoverageGrid.lonOfTileX(1003.0))
    }

    @Test fun emptyAndCappedInputs() {
        assertThat(CoverageGeoJson.cells(emptyList())).isEqualTo(GeoJsonBuilder.EMPTY)
        assertThat(CoverageGeoJson.cells(listOf(CoverageCellSet(LongArray(0), 0)))).isEqualTo(GeoJsonBuilder.EMPTY)
        val scattered = LongArray(100) { CoverageGrid.pack(it * 3, 10) } // no two neighbours: 100 runs
        assertThat(features(CoverageGeoJson.cells(listOf(CoverageCellSet(scattered, 0)), maxFeatures = 40)).length()).isEqualTo(40)
    }

    @Test fun groupsKeepTheirOwnColours() {
        val a = CoverageCellSet(longArrayOf(CoverageGrid.pack(1, 1)), 0xFFFF0000.toInt())
        val b = CoverageCellSet(longArrayOf(CoverageGrid.pack(1, 5)), 0xFF00FF00.toInt())
        val f = features(CoverageGeoJson.cells(listOf(a, b)))
        assertThat(f.obj(0).props().getValue("ftc").jsonPrimitive.content).isEqualTo("#FF0000")
        assertThat(f.obj(1).props().getValue("ftc").jsonPrimitive.content).isEqualTo("#00FF00")
    }

    @Test fun sweepLinesCarryStateIndexAndColour() {
        val proj = LocalProjection(50.0, 14.0)
        val area = GeoPolygon(listOf(
            proj.toGeo(LocalProjection.Pt(-30.0, -10.0)), proj.toGeo(LocalProjection.Pt(30.0, -10.0)),
            proj.toGeo(LocalProjection.Pt(30.0, 10.0)), proj.toGeo(LocalProjection.Pt(-30.0, 10.0)),
        ))
        val plan = (SweepPlanner.plan(area, 5.0) as SweepResult.Ok).plan
        val states = plan.lines.map { if (it.index == 0) SweepLineState.DONE else if (it.index == 1) SweepLineState.NEXT else SweepLineState.TODO }
        val json = CoverageGeoJson.sweepLines(plan, states, IntArray(plan.lines.size) { 0xFF123456.toInt() })
        val f = features(json)
        assertThat(f.length()).isEqualTo(plan.lines.size)
        assertThat(f.obj(0).props().getValue("fts").jsonPrimitive.content).isEqualTo("done")
        assertThat(f.obj(1).props().getValue("fts").jsonPrimitive.content).isEqualTo("next")
        assertThat(f.obj(1).props().getValue("fti").jsonPrimitive.int).isEqualTo(1)
        assertThat(f.obj(2).props().getValue("ftc").jsonPrimitive.content).isEqualTo("#123456")
        val ends = features(CoverageGeoJson.sweepNextEnds(plan, 1, 0xFF00AA00.toInt()))
        assertThat(ends.length()).isEqualTo(2)
        assertThat(CoverageGeoJson.sweepNextEnds(plan, null, 0)).isEqualTo(GeoJsonBuilder.EMPTY)
    }

    @Test fun areaFillAndOutlineHandleHoles() {
        val proj = LocalProjection(50.0, 14.0)
        fun sq(r: Double) = listOf(
            proj.toGeo(LocalProjection.Pt(-r, -r)), proj.toGeo(LocalProjection.Pt(r, -r)),
            proj.toGeo(LocalProjection.Pt(r, r)), proj.toGeo(LocalProjection.Pt(-r, r)),
        )
        val shape = GeoPolygon(sq(40.0), listOf(sq(10.0)))
        val fill = features(CoverageGeoJson.areaFill(shape)).obj(0)
        assertThat(fill.coords().size).isEqualTo(2) // outer ring and one hole
        assertThat(features(CoverageGeoJson.areaOutline(shape)).length()).isEqualTo(2)
        assertThat(CoverageGeoJson.areaFill(GeoPolygon(listOf(GeoPoint(1.0, 1.0))))).isEqualTo(GeoJsonBuilder.EMPTY)
    }

    @Test fun draftShowsVerticesAndClosesFromThreePoints() {
        val pts = listOf(LatLon(50.0, 14.0), LatLon(50.001, 14.0), LatLon(50.001, 14.001))
        assertThat(CoverageGeoJson.draft(emptyList(), 0)).isEqualTo(GeoJsonBuilder.EMPTY)
        assertThat(features(CoverageGeoJson.draft(pts.take(1), 0)).length()).isEqualTo(1)
        assertThat(features(CoverageGeoJson.draft(pts.take(2), 0)).length()).isEqualTo(3) // line + two vertices
        val three = features(CoverageGeoJson.draft(pts, 0))
        assertThat(three.length()).isEqualTo(4)
        assertThat(three.obj(0).coords().size).isEqualTo(4) // closed
    }
}
