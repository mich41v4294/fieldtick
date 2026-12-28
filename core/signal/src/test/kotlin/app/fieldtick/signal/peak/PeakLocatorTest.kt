package app.fieldtick.signal.peak

import com.google.common.truth.Truth.assertThat
import java.util.Random
import kotlin.math.abs
import org.junit.Test

class PeakLocatorTest {
    private val straight = listOf(0.0 to 0.0, 80.0 to 0.0)

    private fun run(spec: WalkSpec, params: PeakParams = PeakParams()): Pair<PeakResult, Synthetic> {
        val syn = SyntheticWalks.simulate(spec)
        return PeakLocator.estimate(syn.readings, syn.fixes, spec.backgroundCps, params) to syn
    }

    private fun found(r: PeakResult) = (r as PeakResult.Found).estimate

    @Test fun sourceBesideThePath_isFoundWithinFewMetres() {
        val (r, syn) = run(WalkSpec(straight, source = 40.0 to 4.0, amplitude = 1000.0, gpsSigmaM = 3.0, seed = 7))
        val e = found(r)
        assertThat(syn.errorM(e.lat, e.lon)).isLessThan(6.0)
        assertThat(e.radiusM).isAtLeast(1.0)
    }

    @Test fun sourceOnThePath_isFoundAlongTheWalk() {
        val (r, syn) = run(WalkSpec(straight, source = 30.0 to 0.0, seed = 3, gpsSigmaM = 3.0))
        val e = found(r)
        assertThat(syn.errorM(e.lat, e.lon)).isLessThan(5.0)
    }

    @Test fun withoutLagCorrectionTheEstimateWouldBeLate() {
        // Same walk, but the model is told the detector has no lag: the pin lands beyond the source along the walk.
        var late = 0.0
        var corrected = 0.0
        var n = 0
        for (seed in 1L..30L) {
            val spec = WalkSpec(straight, speedMps = 1.5, source = 40.0 to 3.0, lagS = 3.0, gpsSigmaM = 2.0, seed = seed)
            val syn = SyntheticWalks.simulate(spec)
            val withLag = PeakLocator.estimate(syn.readings, syn.fixes, 5.0, PeakParams(detectorLagS = 3.0))
            val noLag = PeakLocator.estimate(syn.readings, syn.fixes, 5.0, PeakParams(detectorLagS = 0.0))
            if (withLag is PeakResult.Found && noLag is PeakResult.Found) {
                corrected += syn.errorM(withLag.estimate.lat, withLag.estimate.lon)
                late += syn.errorM(noLag.estimate.lat, noLag.estimate.lon)
                n++
            }
        }
        assertThat(n).isAtLeast(20)
        assertThat(corrected / n).isLessThan(late / n)
    }

    @Test fun peakBehindTheUser_guidanceSaysBehind() {
        val (r, _) = run(WalkSpec(straight, source = 40.0 to 1.0, gpsSigmaM = 2.0, seed = 5))
        val e = found(r)
        // The user keeps walking east; 10 m beyond the source the peak is behind (west).
        val proj = app.fieldtick.model.coverage.LocalProjection(50.0, 14.0)
        val me = proj.toGeo(app.fieldtick.model.coverage.LocalProjection.Pt(52.0, 0.0))
        val g = PeakGuidance.from(e, me.lat, me.lon, headingDeg = 90.0)
        assertThat(g.side).isEqualTo(PeakSide.BEHIND)
        assertThat(g.distanceM).isWithin(7.0).of(12.0)
        assertThat(g.inside).isFalse()
    }

    @Test fun guidanceInsideTheCircle_andWithoutHeading() {
        val (r, _) = run(WalkSpec(straight, source = 40.0 to 1.0, gpsSigmaM = 2.0, seed = 5))
        val e = found(r)
        val g = PeakGuidance.from(e, e.lat, e.lon, headingDeg = null)
        assertThat(g.inside).isTrue()
        assertThat(g.side).isNull()
    }

    @Test fun stationaryUser_hasNoPath() {
        val spec = WalkSpec(listOf(0.0 to 0.0, 0.5 to 0.0), speedMps = 0.05, source = 1.0 to 1.0, gpsSigmaM = 3.0, seed = 2, standStillS = 30)
        val (r, _) = run(spec)
        assertThat(r).isInstanceOf(PeakResult.Unavailable::class.java)
    }

    @Test fun noSource_noPeak() {
        val (r, _) = run(WalkSpec(straight, source = 40.0 to 3.0, amplitude = 0.0, seed = 11))
        assertThat(r).isInstanceOf(PeakResult.Unavailable::class.java)
    }

    @Test fun poorGps_isRefused() {
        val (r, _) = run(WalkSpec(straight, source = 40.0 to 3.0, gpsSigmaM = 30.0, seed = 4))
        assertThat((r as PeakResult.Unavailable).reason).isAnyOf(PeakUnavailable.POOR_GPS, PeakUnavailable.TOO_UNCERTAIN)
    }

    @Test fun tooLittleData_isRefused() {
        val spec = WalkSpec(straight, source = 40.0 to 3.0, seed = 4)
        val syn = SyntheticWalks.simulate(spec)
        val r = PeakLocator.estimate(syn.readings.take(3), syn.fixes.take(3), 5.0)
        assertThat((r as PeakResult.Unavailable).reason).isEqualTo(PeakUnavailable.TOO_LITTLE_DATA)
    }

    @Test fun gpsGapNearThePeak_stillEstimates_orSaysSo() {
        val (r, syn) = run(WalkSpec(straight, source = 40.0 to 3.0, gpsSigmaM = 3.0, gpsGaps = listOf(36..40), seed = 9))
        when (r) {
            is PeakResult.Found -> assertThat(syn.errorM(r.estimate.lat, r.estimate.lon)).isLessThan(9.0)
            is PeakResult.Unavailable -> assertThat(r.reason).isNotNull()
        }
    }

    @Test fun nonFiniteInput_isIgnored() {
        val spec = WalkSpec(straight, source = 40.0 to 3.0, seed = 4, gpsSigmaM = 3.0)
        val syn = SyntheticWalks.simulate(spec)
        val readings = syn.readings + PeakReading(1, Double.NaN, 1.0) + PeakReading(2, 5.0, 0.0)
        val fixes = syn.fixes + PeakFix(3, Double.NaN, 14.0, 3.0)
        val r = PeakLocator.estimate(readings, fixes, 5.0)
        assertThat(r).isInstanceOf(PeakResult.Found::class.java)
    }

    @Test fun deterministic() {
        val spec = WalkSpec(straight, source = 40.0 to 3.0, seed = 4, gpsSigmaM = 3.0)
        val a = run(spec).first
        val b = run(spec).first
        assertThat(a).isEqualTo(b)
    }

    /** The accuracy target: median error and radius coverage over a spread of walks. Prints the distribution. */
    @Test fun accuracyDistribution_onRandomWalks() {
        val rnd = Random(2026)
        val errors = ArrayList<Double>()
        val along = ArrayList<Double>()
        val radii = ArrayList<Double>()
        var covered = 0
        var found = 0
        val total = 300
        repeat(total) { i ->
            val offset = rnd.nextDouble() * 6.0 * (if (rnd.nextBoolean()) 1 else -1)
            val alongPos = 25.0 + rnd.nextDouble() * 30.0
            val speed = 0.5 + rnd.nextDouble() * 1.0
            val lag = 1.0 + rnd.nextDouble() * 2.0
            val sigma = 3.0 + rnd.nextDouble() * 2.0
            val corr = if (rnd.nextBoolean()) 0.0 else 0.7
            val amp = 200.0 + rnd.nextDouble() * 800.0
            val spec = WalkSpec(straight, speedMps = speed, source = alongPos to offset, amplitude = amp, lagS = lag,
                gpsSigmaM = sigma, gpsCorrelation = corr, seed = 1000L + i)
            val syn = SyntheticWalks.simulate(spec)
            val r = PeakLocator.estimate(syn.readings, syn.fixes, 5.0) // assumed lag stays the default 2 s
            if (r is PeakResult.Found) {
                found++
                val err = syn.errorM(r.estimate.lat, r.estimate.lon)
                errors += err
                along += abs(syn.proj.x(r.estimate.lon) - alongPos)
                radii += r.estimate.radiusM
                if (err <= r.estimate.radiusM) covered++
            }
        }
        errors.sort(); radii.sort(); along.sort()
        fun pct(l: List<Double>, p: Double) = l[((l.size - 1) * p).toInt()]
        println("PEAKLOCATOR walks=$total found=$found covered=${covered * 100 / found}% " +
            "err median=${"%.1f".format(pct(errors, 0.5))} p80=${"%.1f".format(pct(errors, 0.8))} p95=${"%.1f".format(pct(errors, 0.95))} max=${"%.1f".format(errors.last())} " +
            "along-track median=${"%.1f".format(pct(along, 0.5))} p95=${"%.1f".format(pct(along, 0.95))} " +
            "radius median=${"%.1f".format(pct(radii, 0.5))} p95=${"%.1f".format(pct(radii, 0.95))}")
        assertThat(found.toDouble() / total).isAtLeast(0.6)
        assertThat(pct(errors, 0.5)).isAtMost(4.0)
        assertThat(covered.toDouble() / found).isAtLeast(0.8)
    }
}
