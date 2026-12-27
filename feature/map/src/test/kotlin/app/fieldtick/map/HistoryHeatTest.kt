package app.fieldtick.map

import app.fieldtick.model.AlarmLevel
import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test

class HistoryHeatTest {
    private val scale = DoseColorScale()

    private fun cell(lat: Double, mean: Double, max: Double = mean, n: Int = 5) =
        HistoryHeatCell(GeoBounds(lat, 14.0, lat + 0.0001, 14.0002), n, mean, max)

    private fun features(s: String) = Json.parseToJsonElement(s).jsonObject["features"]!!.jsonArray.map { it.jsonObject }
    private fun props(f: kotlinx.serialization.json.JsonObject) = f["properties"]!!.jsonObject

    @Test
    fun `ramp lightness rises monotonically so it reads in greyscale and for colour-blind users`() {
        val l = (0..100).map { HeatRamp.lightness(HeatRamp.colorAt(it / 100.0)) }
        for (i in 1 until l.size) assertThat(l[i]).isAtLeast(l[i - 1] - 1e-9)
        assertThat(l.last() - l.first()).isGreaterThan(60.0)
        // Neighbouring steps are perceptually even: no step swallows more than 4x the average.
        val steps = (1 until l.size).map { l[it] - l[it - 1] }
        assertThat(steps.max()).isLessThan(4 * (l.last() - l.first()) / 100.0)
    }

    @Test
    fun `ramp ends and stops are valid`() {
        assertThat(HeatRamp.colorAt(-1.0)).isEqualTo(HeatRamp.STOPS.first())
        assertThat(HeatRamp.colorAt(2.0)).isEqualTo(HeatRamp.STOPS.last())
        assertThat(HeatRamp.STOPS.all { (it ushr 24) == 0xFF }).isTrue()
    }

    @Test
    fun `colour follows the dose ladder and the user's thresholds`() {
        val calm = HeatRamp.colorArgb(scale, 0.1)
        val notice = HeatRamp.colorArgb(scale, 1.0)
        val warning = HeatRamp.colorArgb(scale, 10.0)
        val danger = HeatRamp.colorArgb(scale, 100.0)
        assertThat(listOf(calm, notice, warning, danger).distinct()).hasSize(4)
        assertThat(HeatRamp.lightness(notice)).isGreaterThan(HeatRamp.lightness(calm))
        assertThat(HeatRamp.lightness(warning)).isGreaterThan(HeatRamp.lightness(notice))
        assertThat(HeatRamp.lightness(danger)).isGreaterThan(HeatRamp.lightness(warning))
        assertThat(danger).isEqualTo(HeatRamp.STOPS.last())
        // Raising the notice threshold moves the notice colour up the dose axis.
        val strict = DoseColorScale(app.fieldtick.model.AlarmConfig(doseRateNotice = 0.5, doseRateWarning = 5.0, doseRateDanger = 50.0))
        assertThat(HeatRamp.colorArgb(strict, 0.5)).isEqualTo(HeatRamp.colorArgb(scale, 1.0))
        // A known background lifts a x4 pile that is far below the absolute notice level.
        val withBg = DoseColorScale(backgroundMicroSvH = 0.08)
        assertThat(HeatRamp.lightness(HeatRamp.colorArgb(withBg, 0.32))).isGreaterThan(HeatRamp.lightness(HeatRamp.colorArgb(scale, 0.32)))
        assertThat(HeatRamp.colorArgb(scale, Double.NaN)).isEqualTo(HeatRamp.colorArgb(scale, 0.0))
    }

    @Test
    fun `legend ticks ascend with the user's thresholds`() {
        val t = HeatRamp.ticks(scale)
        assertThat(t.map { it.band }).containsExactly(MapBand.ELEVATED, MapBand.NOTICE, MapBand.WARNING, MapBand.DANGER).inOrder()
        assertThat(t.map { it.microSvH }).containsExactly(0.3, 1.0, 10.0, 100.0).inOrder()
        assertThat(t.map { it.fraction }).isInStrictOrder()
        assertThat(t.last().fraction).isEqualTo(1f)
    }

    @Test
    fun `every heat layer uses the one ramp at the same ladder position`() {
        for (v in listOf(0.02, 0.1, 0.3, 0.7, 1.0, 3.0, 10.0, 50.0, 100.0, 500.0)) {
            assertThat(scale.heatColorArgb(v)).isEqualTo(HeatRamp.colorArgb(scale, v))
        }
    }

    @Test
    fun `geojson draws the hottest cell last and fainter single-sample cells`() {
        val cells = listOf(cell(50.0, 0.1, n = 1), cell(50.001, 2.0, max = 12.0, n = 9), cell(50.002, 0.5, n = 3))
        val max = features(HistoryHeatGeoJson.build(cells, scale, HeatStat.MAX))
        assertThat(max).hasSize(3)
        assertThat(props(max.last())["color"]!!.jsonPrimitive.content).isEqualTo(HeatRamp.colorHex(scale, 12.0))
        assertThat(props(max.first())["a"]!!.jsonPrimitive.content.toDouble()).isLessThan(1.0)
        assertThat(props(max.last())["a"]!!.jsonPrimitive.content.toDouble()).isEqualTo(1.0)
        // Mean mode colours the same cell by its mean instead.
        val mean = features(HistoryHeatGeoJson.build(cells, scale, HeatStat.MEAN))
        assertThat(props(mean.last())["color"]!!.jsonPrimitive.content).isEqualTo(HeatRamp.colorHex(scale, 2.0))
        assertThat(HistoryHeatGeoJson.build(emptyList(), scale, HeatStat.MAX)).isEqualTo(GeoJsonBuilder.EMPTY)
    }

    @Test
    fun `geojson budget keeps the highest cells`() {
        val cells = (0 until 100).map { cell(50.0 + it * 0.001, it / 10.0) }.shuffled()
        val f = features(HistoryHeatGeoJson.build(cells, scale, HeatStat.MEAN, maxCells = 10))
        assertThat(f).hasSize(10)
        val lowest = HeatRamp.colorHex(scale, 9.0)
        assertThat(f.map { props(it)["color"]!!.jsonPrimitive.content }).doesNotContain(HeatRamp.colorHex(scale, 0.0))
        assertThat(lowest).isNotEmpty()
    }

    @Test
    fun `every alarm band has its own marker shape`() {
        assertThat(MapBand.entries.map { FindStyle.shape(it) }.distinct()).hasSize(MapBand.entries.size)
    }

    @Test
    fun `find colour and shape come from dose and alarm level`() {
        val calm = MapFind("a", 50.0, 14.0, "a", 0.1)
        val hot = MapFind("b", 50.0, 14.0, "b", 25.0)
        val alarmed = MapFind("c", 50.0, 14.0, "c", null, AlarmLevel.DANGER)
        assertThat(FindStyle.band(calm, scale)).isEqualTo(MapBand.CALM)
        assertThat(FindStyle.band(hot, scale)).isEqualTo(MapBand.WARNING)
        assertThat(FindStyle.band(alarmed, scale)).isEqualTo(MapBand.DANGER)
        assertThat(FindStyle.shape(MapBand.CALM)).isNotEqualTo(FindStyle.shape(MapBand.WARNING))
        assertThat(FindStyle.bucket(calm, scale)).isLessThan(FindStyle.bucket(hot, scale))
        assertThat(FindStyle.bucket(alarmed, scale)).isEqualTo(FindStyle.BUCKETS - 1)
        assertThat(FindStyle.bucketArgb(FindStyle.bucket(hot, scale))).isNotEqualTo(FindStyle.bucketArgb(FindStyle.bucket(calm, scale)))
        assertThat(FindStyle.imageName(FindShape.STAR, 3)).isEqualTo("ft-find-star-3")
        // An unknown dose never looks alarming.
        assertThat(FindStyle.band(MapFind("d", 50.0, 14.0, "d"), scale)).isEqualTo(MapBand.CALM)
    }

    @Test
    fun `prefs report whether a filter is active`() {
        assertThat(HeatHistoryPrefs().isFiltered).isFalse()
        assertThat(HeatHistoryPrefs(rangeDays = 30).isFiltered).isTrue()
        assertThat(HeatHistoryPrefs(deviceKey = "x").isFiltered).isTrue()
        assertThat(HeatHistoryPrefs(sessionIds = setOf(1)).isFiltered).isTrue()
    }

    @Test fun aFindWithNoDoseRateAndNoAlarmIsUnmeasuredAndLooksDifferent() {
        val scale = DoseColorScale(backgroundMicroSvH = 0.1)
        val none = MapFind("1", 50.0, 14.0, "x", null, app.fieldtick.model.AlarmLevel.NONE)
        val calm = none.copy(doseRateMicroSvH = 0.1)
        val alarmed = none.copy(level = app.fieldtick.model.AlarmLevel.WARNING)
        assertThat(FindStyle.isUnmeasured(none)).isTrue()
        assertThat(FindStyle.isUnmeasured(calm)).isFalse()
        assertThat(FindStyle.isUnmeasured(alarmed)).isFalse()
        assertThat(FindStyle.shapeOf(none, scale)).isEqualTo(FindShape.UNMEASURED)
        assertThat(FindStyle.shapeOf(calm, scale)).isEqualTo(FindShape.CIRCLE)
        assertThat(FindStyle.colorArgb(none, scale)).isEqualTo(FindStyle.UNMEASURED_ARGB)
        assertThat(FindStyle.colorArgb(none, scale)).isNotEqualTo(FindStyle.colorArgb(calm, scale))
    }
}
