package app.fieldtick.map

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test
import kotlin.math.sin

class TrackLineBuilderTest {
    private val scale = DoseColorScale()

    /** A wiggly walk northwards at ~0.8 m per sample; a hotspot between samples [hotFrom, hotTo). */
    private fun walk(n: Int, hotFrom: Int = -1, hotTo: Int = -1, lat0: Double = 50.0) = List(n) { i ->
        MapTrackPoint(
            lat0 + i * 0.8 / 111_320.0,
            14.0 + sin(i / 25.0) * 15 / GeoMath.metersPerDegLon(50.0),
            if (i in hotFrom until hotTo) 2.0 else 0.12,
            elapsedMs = i * 1000L,
        )
    }

    private fun lines(json: String) = Json.parseToJsonElement(json).jsonObject["features"]!!.jsonArray.map { it.jsonObject }

    private fun coords(f: kotlinx.serialization.json.JsonObject): List<Pair<Double, Double>> =
        (f["geometry"]!!.jsonObject["coordinates"] as JsonArray).map { c -> c.jsonArray.let { it[1].jsonPrimitive.content.toDouble() to it[0].jsonPrimitive.content.toDouble() } }

    @Test
    fun `short track lives entirely in the tail`() {
        val b = TrackLineBuilder()
        val c = b.update(walk(100), scale)
        assertThat(c.frozenChanged).isFalse()
        assertThat(c.tailChanged).isTrue()
        assertThat(b.frozenGeoJson()).isEqualTo(GeoJsonBuilder.EMPTY)
        assertThat(coords(lines(b.tailGeoJson()).single())).hasSize(100)
        assertThat(b.update(walk(100), scale)).isEqualTo(TrackLineBuilder.Change(frozenChanged = false, tailChanged = false))
    }

    @Test
    fun `single point renders as a dot`() {
        val b = TrackLineBuilder()
        b.update(walk(1), scale)
        val f = lines(b.tailGeoJson()).single()
        assertThat(f["geometry"]!!.jsonObject["type"]!!.jsonPrimitive.content).isEqualTo("Point")
    }

    @Test
    fun `growing track freezes in chunks and stays continuous`() {
        val b = TrackLineBuilder(tailPoints = 100, chunkPoints = 50)
        val all = walk(1000)
        var frozenUpdates = 0
        for (n in 1..all.size) {
            if (b.update(all.subList(0, n), scale).frozenChanged) frozenUpdates++
        }
        assertThat(frozenUpdates).isEqualTo(18) // (1000-100)/50
        val frozen = lines(b.frozenGeoJson())
        val tail = lines(b.tailGeoJson())
        assertThat(frozen).hasSize(1) // single calm run
        val fc = coords(frozen.single())
        val tc = coords(tail.single())
        // Seam: the tail starts exactly where the frozen line ends.
        assertThat(tc.first()).isEqualTo(fc.last())
        assertThat(fc.first().first).isWithin(1e-7).of(all.first().lat)
        assertThat(tc.last().first).isWithin(1e-7).of(all.last().lat)
        // Simplification reduced the frozen vertex count.
        assertThat(b.frozenVertexCount).isLessThan(900)
        // No consecutive duplicate vertices in the frozen line.
        for ((a, c) in fc.zipWithNext()) assertThat(a).isNotEqualTo(c)
    }

    @Test
    fun `band changes split runs that share boundary vertices`() {
        val b = TrackLineBuilder(tailPoints = 50, chunkPoints = 10)
        val all = walk(600, hotFrom = 200, hotTo = 260)
        for (n in 1..all.size) b.update(all.subList(0, n), scale)
        val runs = lines(b.frozenGeoJson())
        assertThat(runs.map { it["properties"]!!.jsonObject["band"]!!.jsonPrimitive.content.toInt() })
            .containsExactly(MapBand.CALM.ordinal, MapBand.NOTICE.ordinal, MapBand.CALM.ordinal).inOrder()
        for ((r1, r2) in runs.zipWithNext()) assertThat(coords(r2).first()).isEqualTo(coords(r1).last())
    }

    @Test
    fun `scale change or new session rebuilds`() {
        val b = TrackLineBuilder(tailPoints = 50, chunkPoints = 10)
        val all = walk(300, hotFrom = 100, hotTo = 120)
        b.update(all, scale)
        val before = b.frozenGeoJson()
        assertThat(before).isNotEqualTo(GeoJsonBuilder.EMPTY)
        // Background known → ratio bands; same points re-coloured.
        val c = b.update(all, DoseColorScale(backgroundMicroSvH = 0.04))
        assertThat(c.frozenChanged).isTrue()
        assertThat(b.frozenGeoJson()).isNotEqualTo(before)
        // New session.
        val other = walk(30, lat0 = 49.0)
        val c2 = b.update(other, scale)
        assertThat(c2.frozenChanged).isTrue()
        assertThat(b.frozenGeoJson()).isEqualTo(GeoJsonBuilder.EMPTY)
        assertThat(coords(lines(b.tailGeoJson()).single()).first().first).isWithin(1e-7).of(49.0)
        // Cleared.
        val c3 = b.update(emptyList(), scale)
        assertThat(c3.tailChanged).isTrue()
        assertThat(b.tailGeoJson()).isEqualTo(GeoJsonBuilder.EMPTY)
    }

    @Test
    fun `jumping straight to a long list freezes everything but the tail at once`() {
        val b = TrackLineBuilder(tailPoints = 240, chunkPoints = 180)
        val all = walk(30_000)
        val c = b.update(all, scale)
        assertThat(c.frozenChanged).isTrue()
        assertThat(lines(b.tailGeoJson()).sumOf { coords(it).size }).isEqualTo(241)
        assertThat(b.frozenVertexCount).isLessThan(20_000)
    }

    @Test
    fun `vertex budget coarsens the frozen line`() {
        val b = TrackLineBuilder(tailPoints = 10, chunkPoints = 10, epsilonMeters = 0.01, minStepMeters = 0.0, maxFrozenVertices = 500)
        // Zig-zag that DP cannot simplify at 1 cm.
        val pts = List(3000) { i -> MapTrackPoint(50.0 + i * 1.0 / 111_320.0, 14.0 + (if (i % 2 == 0) 2.0 else -2.0) / GeoMath.metersPerDegLon(50.0), 0.1) }
        b.update(pts, scale)
        assertThat(b.frozenVertexCount).isAtMost(500)
    }

    @Test
    fun `invalid points are skipped`() {
        val b = TrackLineBuilder()
        val pts = walk(10).toMutableList().also { it[5] = it[5].copy(lat = Double.NaN) }
        b.update(pts, scale)
        assertThat(coords(lines(b.tailGeoJson()).single())).hasSize(9)
    }

    @Test
    fun `a first fix far from the last one does not draw a straight line across the map`() {
        // California, then one second later Banska Stiavnica: the jump must break the line.
        val before = List(30) { MapTrackPoint(37.42 + it * 1e-5, -122.08, 0.12, elapsedMs = it * 1000L, wallMs = it * 1000L) }
        val after = List(30) { MapTrackPoint(48.45 + it * 1e-5, 18.91, 0.12, elapsedMs = (30 + it) * 1000L, wallMs = (30 + it) * 1000L) }
        val b = TrackLineBuilder()
        b.update(before + after, scale)
        val segs = lines(b.tailGeoJson())
        assertThat(segs).hasSize(2)
        for (f in segs) {
            val c = coords(f)
            assertThat(c.maxOf { it.first } - c.minOf { it.first }).isLessThan(0.01)
        }
    }

    @Test
    fun `a jump inside the frozen part breaks the frozen line too`() {
        val b = TrackLineBuilder(tailPoints = 20, chunkPoints = 20)
        val near = walk(100)
        val far = walk(100, lat0 = 51.0).map { it.copy(elapsedMs = it.elapsedMs + 100_000L) }
        b.update(near + far, scale)
        val frozen = lines(b.frozenGeoJson())
        assertThat(frozen.size).isAtLeast(2)
        for (f in frozen) {
            val c = coords(f)
            assertThat(c.maxOf { it.first } - c.minOf { it.first }).isLessThan(0.1)
        }
    }

    @Test
    fun `a car speed hop is not a jump but a hundred kilometres in a second is`() {
        assertThat(app.fieldtick.model.coverage.TrackJumps.isJump(250.0, 10_000)).isFalse() // 25 m/s
        assertThat(app.fieldtick.model.coverage.TrackJumps.isJump(250.0, 1_000)).isTrue()
        assertThat(app.fieldtick.model.coverage.TrackJumps.isJump(100_000.0, 1_000)).isTrue()
        assertThat(app.fieldtick.model.coverage.TrackJumps.isJump(150.0, 1_000)).isFalse()
        assertThat(app.fieldtick.model.coverage.TrackJumps.isJump(50_000.0, 120_000)).isTrue() // 60 s+ gap, 400 m/s
        assertThat(app.fieldtick.model.coverage.TrackJumps.isJump(500.0, null)).isTrue()
    }
}
