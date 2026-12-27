package app.fieldtick.group

import app.fieldtick.model.coverage.GeoPoint
import app.fieldtick.model.coverage.Polyline
import app.fieldtick.model.coverage.SweepLine
import app.fieldtick.model.coverage.SweepMode
import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test
import java.util.Random
import kotlin.math.cos
import kotlin.math.sin
import app.fieldtick.model.coverage.SweepPlan as ModelPlan
import app.fieldtick.model.coverage.SweepPlanCodec as ModelCodec

class SweepPlanWireTest {
    private val ref = GeoPoint(50.0, 14.0)

    private fun ring(cx: Double, cy: Double, a: Double, b: Double, n: Int, noiseM: Double, rnd: Random): List<GeoPoint> {
        val pts = (0 until n).map { i ->
            val t = 2 * Math.PI * i / n
            val x = cx + (a + rnd.nextGaussian() * noiseM) * cos(t); val y = cy + (b + rnd.nextGaussian() * noiseM) * sin(t)
            GeoPoint(ref.lat + y / 111_195.0, ref.lon + x / (111_195.0 * cos(Math.toRadians(ref.lat))))
        }
        return pts + pts.first()
    }

    private fun contours(rings: Int, a0: Double, b0: Double, step: Double, pointsPerRing: Int, noise: Double, seed: Long): ModelPlan {
        val rnd = Random(seed)
        val lines = (0 until rings).map { k ->
            val pts = ring(0.0, 0.0, a0 - k * step, b0 - k * step, pointsPerRing, noise, rnd)
            SweepLine(k, k, pts, Polyline.lengthM(pts), closed = true, elevationM = 300.0 + k * 2)
        }
        return ModelPlan(0.0, step, lines, SweepMode.FOLLOW_CONTOURS)
    }

    /** What the app puts into `params`: PlanParams lines with the planner's `p=` text (deflated, base64url, 0.5 m quantised). */
    private fun groupPlan(p: ModelPlan, id: String): Pair<SweepPlan, String> {
        val text = ModelCodec.encode(p, ref, maxChars = Int.MAX_VALUE, maxToleranceM = 0.0)?.text
            ?: java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(190_000).also(Random(4)::nextBytes)) // the planner's own codec refused: same size class
        val params = "n=Heap\neta=45\nm=FOLLOW_CONTOURS\np=$text"
        val poly = listOf(50.0 to 14.0, 50.0 to 14.004, 50.002 to 14.004, 50.002 to 14.0)
        return SweepPlan(id, poly, 4, 90, p.lines.size, params) to text
    }

    @Test fun polygonOnTheGridAndForeignParamsSurviveTheWire() {
        val params = "n=Halda\neta=40\nzz=\u00e1 weird=value\nopaque line without equals\np=" + "A".repeat(40)
        val plan = SweepPlan("plan-1", listOf(50.1234567 to 14.7654321, 50.1236 to 14.7660, 50.1230 to 14.7663), 4, 135, 12, params)
        val back = SweepPlanWire.decode(SweepPlanWire.encode(plan))!!
        assertThat(back.params).isEqualTo(params)
        assertThat(back.planId).isEqualTo("plan-1"); assertThat(back.lineCount).isEqualTo(12)
        assertThat(back.polygon[0]).isEqualTo(plan.polygon[0]) // the first vertex is exact
        for (i in plan.polygon.indices) {
            assertThat(Math.abs(back.polygon[i].first - plan.polygon[i].first)).isAtMost(3e-6)
            assertThat(Math.abs(back.polygon[i].second - plan.polygon[i].second)).isAtMost(3e-6)
        }
        // canonical is a fixed point: the proposer and every receiver hold the identical polygon
        assertThat(SweepPlanWire.canonical(back)).isEqualTo(back)
        assertThat(SweepPlanWire.canonical(plan)).isEqualTo(back)
    }

    @Test fun malformedAndBombInputIsRejected() {
        assertThat(SweepPlanWire.decode(ByteArray(0))).isNull()
        assertThat(SweepPlanWire.decode(ByteArray(50) { 0x7f })).isNull()
        val bomb = SweepPlanWire.deflate(ByteArray(5_000_000))
        assertThat(SweepPlanWire.inflate(bomb)).isNull()
        val ok = SweepPlanWire.encode(SweepPlan("x", listOf(50.0 to 14.0, 50.0 to 14.001, 50.001 to 14.0), 4, 0, 3))
        assertThat(SweepPlanWire.decode(ok.copyOf(ok.size - 3))).isNull()
    }

    @Test fun sizesStepByStep() {
        val cases = listOf(
            "cone (16 rings, 64 pts)" to contours(16, 80.0, 80.0, 5.0, 64, 0.0, 1),
            "rough dump 380x200 m (45 rings, 4 m)" to contours(45, 190.0, 100.0, 2.2, 700, 0.8, 2),
            "worst fitting (75 rings, 2.2 m, noisy)" to contours(75, 300.0, 200.0, 2.2, 1500, 1.0, 3),
            "over the cap (150 rings, 2 m, 2000 pts)" to contours(150, 400.0, 300.0, 2.0, 2000, 1.0, 4),
        )
        println("SweepSize | p= text chars | step1 pack+deflate bytes (plain deflate of text only) | events | verdict")
        for ((name, plan) in cases) {
            val (gp, text) = groupPlan(plan, "plan-" + name.take(4))
            val chars = gp.params.length
            if (chars > SweepPlanWire.MAX_PARAMS_CHARS) { println("SweepSize $name | chars=$chars | beyond MAX_PARAMS_CHARS | TOO DETAILED (SweepPlanTooDetailedException)"); assertThat(SweepPlanWire.fits(gp)).isFalse(); continue }
            val textOnly = SweepPlanWire.deflate(gp.params.toByteArray()).size // just deflating the text (base64 does not compress): baseline
            val packed = SweepPlanWire.pack(gp).size
            val wire = SweepPlanWire.encode(gp).size
            val events = (wire + SweepPlanWire.PART_BYTES - 1) / SweepPlanWire.PART_BYTES
            val verdict = when {
                chars <= 512 -> "fits the old 512 B cap"
                wire <= SweepPlanWire.PART_BYTES -> "1 event"
                wire <= SweepPlanWire.MAX_TOTAL_BYTES -> "$events parts"
                else -> "TOO DETAILED"
            }
            println("SweepSize $name | chars=$chars (old cap 512 / MAX_STR 4000) | text-only deflate=$textOnly, packed=$packed, wire=$wire | events=$events | $verdict")
        }
    }

    @Test fun aLargePlanTravelsInPartsAndIsAdoptedByEveryone() {
        val net = SimNetwork(5)
        val a = net.node("A"); val b = net.node("B")
        Scenario.linkAll(net, listOf(a, b))
        val g = Scenario.formGroup(net, a, listOf(b))
        val o = Scenario.outing(net, a, g.id, listOf(b))
        val (gp, _) = groupPlan(contours(75, 300.0, 200.0, 2.2, 1500, 1.0, 3), "big")
        val wire = SweepPlanWire.encode(gp).size
        assertThat(wire).isGreaterThan(SweepPlanWire.PART_BYTES) // genuinely multi-part
        a.exec { a.repo.publishSweepPlan(gp) }
        assertThat(net.until(120_000) { b.repo.sweep.value?.plan?.planId == "big" }).isTrue()
        val sa = a.repo.sweep.value!!; val sb = b.repo.sweep.value!!
        assertThat(sb.plan).isEqualTo(sa.plan)
        assertThat(sb.plan.params).isEqualTo(gp.params)
        assertThat(net.errors).isEmpty()
        o.id
    }

    @Test fun aPlanWithMissingPartsIsNotAdopted() {
        val net = SimNetwork(6)
        val a = net.node("A"); val b = net.node("B")
        Scenario.linkAll(net, listOf(a, b))
        val g = Scenario.formGroup(net, a, listOf(b))
        Scenario.outing(net, a, g.id, listOf(b))
        net.cut(a, b)
        val (gp, _) = groupPlan(contours(75, 300.0, 200.0, 2.2, 1500, 1.0, 3), "partial")
        a.exec { a.repo.publishSweepPlan(gp) }
        net.advance(5_000)
        assertThat(b.repo.sweep.value).isNull()
        net.heal(a, b)
        assertThat(net.until(180_000) { b.repo.sweep.value?.plan?.planId == "partial" }).isTrue()
    }

    @Test fun tooDetailedPlansThrowTheSpecificError() {
        val net = SimNetwork(7)
        val a = net.node("A")
        val g = Scenario.formGroup(net, a, emptyList())
        a.exec { a.repo.startOuting(g.id, "o"); a.repo.joinOuting(a.repo.groups.value.first().activeOuting!!.id, null) }
        val rnd = Random(9)
        val noise = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(190_000).also(rnd::nextBytes))
        val huge = SweepPlan("huge", listOf(50.0 to 14.0, 50.0 to 14.001, 50.001 to 14.0), 4, 0, 3, "p=" + noise.take(SweepPlanWire.MAX_PARAMS_CHARS - 2))
        assertThat(SweepPlanWire.fits(huge)).isFalse()
        val ex = assertThrows(SweepPlanTooDetailedException::class.java) { a.exec { a.repo.publishSweepPlan(huge) } }
        assertThat(ex.maxBytes).isEqualTo(SweepPlanWire.MAX_TOTAL_BYTES)
        val ex2 = assertThrows(SweepPlanTooDetailedException::class.java) { a.exec { a.repo.publishSweepPlan(huge.copy(params = "p=" + noise + noise)) } }
        assertThat(ex2.encodedBytes).isGreaterThan(0)
        assertThat(a.repo.sweep.value).isNull()
    }

    private val poly = listOf(50.0 to 14.0, 50.0 to 14.002, 50.001 to 14.002, 50.001 to 14.0)

    @Test fun theSplitIsOverTheProposerAndThoseWhoAcceptedThatPlan() {
        val net = SimNetwork(11)
        val a = net.node("A"); val b = net.node("B"); val c = net.node("C")
        Scenario.linkAll(net, listOf(a, b, c))
        val g = Scenario.formGroup(net, a, listOf(b, c))
        Scenario.outing(net, a, g.id, listOf(b, c))
        a.exec { a.repo.publishSweepPlan(SweepPlan("p1", poly, 4, 0, 10)) }
        assertThat(net.until(120_000) { listOf(a, b, c).all { it.repo.sweep.value?.plan?.planId == "p1" } }).isTrue()
        // nobody answered yet: only the proposer takes lines
        for (n in listOf(a, b, c)) assertThat(n.repo.sweep.value!!.participants).containsExactly(a.id)
        b.exec { b.repo.acceptSweepPlan("p1", true) }
        c.exec { c.repo.acceptSweepPlan("p1", false) }
        assertThat(net.until(120_000) { listOf(a, b, c).all { it.repo.sweep.value?.accepted?.contains(b.id) == true && it.repo.sweep.value?.declined?.contains(c.id) == true } }).isTrue()
        val splits = listOf(a, b, c).map { it.repo.sweep.value!!.assignment() }
        assertThat(splits.toSet()).hasSize(1) // identical on every phone
        assertThat(splits[0].keys).containsExactly(a.id, b.id)
        assertThat(splits[0].values.sumOf { it.size }).isEqualTo(10)
        // a later answer wins: C changes its mind
        c.exec { c.repo.acceptSweepPlan("p1", true) }
        assertThat(net.until(120_000) { listOf(a, b, c).all { it.repo.sweep.value?.accepted?.contains(c.id) == true } }).isTrue()
        assertThat(a.repo.sweep.value!!.assignment().keys).containsExactly(a.id, b.id, c.id)
    }

    @Test fun claimsAndAnswersStayWithTheirOwnPlan() {
        val net = SimNetwork(12)
        val a = net.node("A"); val b = net.node("B")
        Scenario.linkAll(net, listOf(a, b))
        val g = Scenario.formGroup(net, a, listOf(b))
        Scenario.outing(net, a, g.id, listOf(b))
        a.exec { a.repo.publishSweepPlan(SweepPlan("p1", poly, 4, 0, 10)) }
        net.advance(5_000)
        b.exec { b.repo.acceptSweepPlan("p1", true); b.repo.claimSweepLine("p1", 3, true) }
        net.advance(5_000)
        b.exec { b.repo.publishSweepPlan(SweepPlan("p2", poly, 5, 90, 8)) }
        assertThat(net.until(120_000) { a.repo.sweep.value?.plan?.planId == "p2" }).isTrue()
        val plans = a.repo.sweepPlans.value
        assertThat(plans.keys).containsExactly("p1", "p2")
        assertThat(plans.getValue("p1").claims[3]).isEqualTo(b.id)
        assertThat(plans.getValue("p1").accepted).containsExactly(a.id, b.id)
        assertThat(plans.getValue("p2").claims).isEmpty()
        assertThat(plans.getValue("p2").accepted).containsExactly(b.id) // A has not answered the newer plan
    }

    @Test fun aPlanFromAClockFarInTheFutureWaitsUntilThisClockCatchesUp() {
        val net = SimNetwork(13)
        val cfg = GroupConfig(sweepMaxFutureMs = 60_000)
        val a = net.node("A", skewMs = 600_000, config = cfg); val b = net.node("B", config = cfg)
        Scenario.linkAll(net, listOf(a, b))
        val g = Scenario.formGroup(net, a, listOf(b))
        Scenario.outing(net, a, g.id, listOf(b))
        a.exec { a.repo.publishSweepPlan(SweepPlan("late", poly, 4, 0, 10)) }
        net.advance(20_000)
        assertThat(b.repo.sweep.value).isNull() // ten minutes ahead: not eligible yet
        assertThat(net.until(660_000) { b.repo.sweep.value?.plan?.planId == "late" }).isTrue()
    }
}
