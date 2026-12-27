package app.fieldtick.sessions.model

import app.fieldtick.sessions.fixtures.CatalogueFixtures.item
import app.fieldtick.sessions.fixtures.CatalogueFixtures.rock
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.system.measureNanoTime

class CatalogueTest {
    private val u = "URANIUM"
    private val th = "THORIUM"
    private val k = "POTASSIUM"
    private val ut = "URANIUM_THORIUM"

    private val items = listOf(
        item(1, "Autunit", net = 1.84, hint = u, site = "Jáchymov", photo = true),
        item(2, "Thorianit", net = 0.62, hint = th, site = "Příbram"),
        item(3, "Žula", net = 0.31, hint = k, site = "Jáchymov"),
        item(4, "Smíšená ruda", net = 0.95, hint = ut, site = "Krásno", photo = true),
        item(5, "Bez pozadí", net = 4.0, bg = false, site = ""),
        item(6, "Neznámý", net = 0.40, hint = null, site = "Příbram"),
    )

    private fun ids(l: List<CatalogueItem>) = l.map { it.find.id }

    @Test fun chainOfMapsStoredHints() {
        assertThat(items.map { it.chain }).containsExactly(
            CatalogueChain.URANIUM, CatalogueChain.THORIUM, CatalogueChain.POTASSIUM, CatalogueChain.MIXED, CatalogueChain.UNKNOWN, CatalogueChain.UNKNOWN,
        ).inOrder()
        assertThat(item(9, hint = "CESIUM_137").chain).isEqualTo(CatalogueChain.OTHER)
        // An insufficient or missing hint is unknown, never a guess.
        assertThat(item(9, hint = u).copy(rock = rock(9, 1.0, hint = u, confidence = "INSUFFICIENT")).chain).isEqualTo(CatalogueChain.UNKNOWN)
    }

    @Test fun scoreSortRanksKnownBackgroundFirstThenNet() {
        // The 4.0 µSv/h rock has no background: its "net" is gross, so it must not top the ranking.
        assertThat(ids(Catalogue.sort(items, CatalogueSort.SCORE))).containsExactly(1L, 4L, 2L, 6L, 3L, 5L).inOrder()
        assertThat(ids(Catalogue.sort(items, CatalogueSort.NET_DOSE)).first()).isEqualTo(5L)
    }

    @Test fun ratioDateAndNameSorts() {
        val withRatio = listOf(item(1, net = 1.0), item(2, net = 1.0, bg = false), item(3, net = 1.0))
        assertThat(ids(Catalogue.sort(withRatio, CatalogueSort.RATIO)).last()).isEqualTo(2L) // no ratio last
        assertThat(ids(Catalogue.sort(items, CatalogueSort.NEWEST))).containsExactly(6L, 5L, 4L, 3L, 2L, 1L).inOrder()
        assertThat(ids(Catalogue.sort(items, CatalogueSort.OLDEST))).containsExactly(1L, 2L, 3L, 4L, 5L, 6L).inOrder()
        // Names sort without diacritics and unnamed rocks go last.
        val named = listOf(item(1, "Žula"), item(2, ""), item(3, "Autunit"), item(4, "Šachta"))
        assertThat(ids(Catalogue.sort(named, CatalogueSort.NAME))).containsExactly(3L, 4L, 1L, 2L).inOrder()
    }

    @Test fun filtersCombine() {
        val f = { c: CatalogueFilter -> ids(Catalogue.filter(items, c)) }
        assertThat(f(CatalogueFilter())).hasSize(6)
        assertThat(f(CatalogueFilter(chains = setOf(CatalogueChain.URANIUM, CatalogueChain.MIXED)))).containsExactly(1L, 4L)
        assertThat(f(CatalogueFilter(chains = setOf(CatalogueChain.UNKNOWN)))).containsExactly(5L, 6L)
        assertThat(f(CatalogueFilter(site = "Jáchymov"))).containsExactly(1L, 3L)
        assertThat(f(CatalogueFilter(withPhotoOnly = true))).containsExactly(1L, 4L)
        assertThat(f(CatalogueFilter(site = "Jáchymov", withPhotoOnly = true))).containsExactly(1L)
        // Search is diacritic-insensitive over name and site, all terms must match.
        assertThat(f(CatalogueFilter(query = "jachymov"))).containsExactly(1L, 3L)
        assertThat(f(CatalogueFilter(query = "zula jachymov"))).containsExactly(3L)
        assertThat(f(CatalogueFilter(query = "nothing like this"))).isEmpty()
        // The unknown-background rock is never "significant": its net is gross.
        assertThat(f(CatalogueFilter(significantOnly = true))).doesNotContain(5L)
    }

    @Test fun significantOnlyDropsNoiseRocks() {
        val noise = item(7, "Šum", net = 0.05, sigma = 0.05) // 1σ
        val real = item(8, "Pravá", net = 1.0, sigma = 0.05)
        assertThat(ids(Catalogue.filter(listOf(noise, real), CatalogueFilter(significantOnly = true)))).containsExactly(8L)
    }

    @Test fun groupingBySiteAndChain() {
        val sorted = Catalogue.sort(items, CatalogueSort.SCORE)
        val bySite = Catalogue.group(sorted, CatalogueGroup.SITE)
        // Sites alphabetical without diacritics, the unnamed site last; items keep the sort order inside.
        assertThat(bySite.map { it.site }).containsExactly("Jáchymov", "Krásno", "Příbram", "").inOrder()
        assertThat(ids(bySite[0].items)).containsExactly(1L, 3L).inOrder()
        val byChain = Catalogue.group(sorted, CatalogueGroup.CHAIN)
        assertThat(byChain.map { it.chain }).containsExactly(
            CatalogueChain.URANIUM, CatalogueChain.THORIUM, CatalogueChain.POTASSIUM, CatalogueChain.MIXED, CatalogueChain.UNKNOWN,
        ).inOrder()
        assertThat(Catalogue.group(emptyList(), CatalogueGroup.SITE)).isEmpty()
        assertThat(Catalogue.group(sorted, CatalogueGroup.NONE)).hasSize(1)
    }

    @Test fun arrangeAppliesFilterSortAndGroup() {
        val s = Catalogue.arrange(items, CatalogueControls(CatalogueFilter(site = "Příbram"), CatalogueSort.OLDEST, CatalogueGroup.CHAIN))
        assertThat(s.map { it.chain }).containsExactly(CatalogueChain.THORIUM, CatalogueChain.UNKNOWN).inOrder()
        assertThat(s.sumOf { it.items.size }).isEqualTo(2)
    }

    @Test fun sitesAndChainCounts() {
        assertThat(Catalogue.sites(items)).containsExactly("Jáchymov" to 2, "Příbram" to 2, "Krásno" to 1).inOrder()
        assertThat(Catalogue.chainCounts(items)[CatalogueChain.UNKNOWN]).isEqualTo(2)
    }

    // ---- compare -------------------------------------------------------------------------------

    @Test fun compareSeparatesSignificantFromTooCloseToCall() {
        val a = item(1, net = 1.84, sigma = 0.06)
        val tied = item(2, net = 1.79, sigma = 0.09) // 0.05 apart, combined σ 0.108 -> 0.46σ
        val lower = item(3, net = 0.62, sigma = 0.04) // far below
        val c = Catalogue.compare(listOf(lower, a, tied))
        assertThat(c.entries.map { it.standing }).containsExactly(
            Catalogue.Standing.LOWER, Catalogue.Standing.HIGHEST, Catalogue.Standing.TIED_WITH_HIGHEST,
        ).inOrder()
        assertThat(c.entries[2].sigmasFromHighest!!).isWithin(0.05).of(0.46)
        assertThat(c.entries[0].sigmasFromHighest!!).isGreaterThan(10.0)
        assertThat(c.allTied).isFalse()
        assertThat(c.pairs).hasSize(3)
    }

    @Test fun allTiedWhenEverythingOverlaps() {
        val c = Catalogue.compare(listOf(item(1, net = 1.00, sigma = 0.10), item(2, net = 1.05, sigma = 0.10), item(3, net = 0.95, sigma = 0.10)))
        assertThat(c.allTied).isTrue()
        assertThat(c.entries.count { it.standing == Catalogue.Standing.HIGHEST }).isEqualTo(1)
    }

    @Test fun twoSigmaBoundaryIsSharp() {
        // Combined σ = 0.1; difference 0.19 is 1.9σ (too close), 0.21 is 2.1σ (significant).
        val sigma = 0.1 / Math.sqrt(2.0)
        val top = item(1, net = 1.0, sigma = sigma)
        assertThat(Catalogue.compare(listOf(top, item(2, net = 0.81, sigma = sigma))).entries[1].standing).isEqualTo(Catalogue.Standing.TIED_WITH_HIGHEST)
        assertThat(Catalogue.compare(listOf(top, item(2, net = 0.79, sigma = sigma))).entries[1].standing).isEqualTo(Catalogue.Standing.LOWER)
    }

    @Test fun crossDeviceAddsCalibrationUncertaintyAndCanTieWhatSameDeviceSeparates() {
        // 1.0 vs 0.85 with σ 0.03 each: 3.5σ on one detector model, but 15 % systematic across models makes it too close.
        val same = Catalogue.compare(listOf(item(1, net = 1.0, sigma = 0.03), item(2, net = 0.85, sigma = 0.03)))
        assertThat(same.entries[1].standing).isEqualTo(Catalogue.Standing.LOWER)
        val cross = Catalogue.compare(listOf(item(1, net = 1.0, sigma = 0.03), item(2, net = 0.85, sigma = 0.03, model = "RC-103")))
        assertThat(cross.entries[1].standing).isEqualTo(Catalogue.Standing.TIED_WITH_HIGHEST)
        assertThat(cross.entries[1].crossDevice).isTrue()
    }

    @Test fun rocksWithoutBackgroundGetNoVerdict() {
        val c = Catalogue.compare(listOf(item(1, net = 9.0, bg = false), item(2, net = 1.0), item(3, net = 0.5)))
        assertThat(c.entries[0].standing).isEqualTo(Catalogue.Standing.NOT_COMPARABLE)
        assertThat(c.entries[1].standing).isEqualTo(Catalogue.Standing.HIGHEST) // the 9.0 µSv/h gross value does not set the reference
        val none = Catalogue.compare(listOf(item(1, bg = false), item(2, bg = false)))
        assertThat(none.anyComparable).isFalse()
    }

    @Test fun compareNeedsTwoToFourRocks() {
        val one = runCatching { Catalogue.compare(listOf(item(1))) }
        val five = runCatching { Catalogue.compare((1L..5L).map { item(it) }) }
        assertThat(one.isFailure).isTrue()
        assertThat(five.isFailure).isTrue()
    }

    // ---- spectrum overlay ----------------------------------------------------------------------

    @Test fun spectrumCurveIsAreaNormalisedSoMeasuringTimeDoesNotMatter() {
        val cal = app.fieldtick.signal.spectrum.EnergyCalibration(0.0, 3.0, 0.0) // 3 keV per channel, 1024 channels -> 3 MeV
        val counts = LongArray(1024) { 100L + (if (it in 200..210) 5000L else 0L) }
        val short = app.fieldtick.signal.spectrum.SpectrumData.fromCounts(counts, 60.0, cal)
        val long = app.fieldtick.signal.spectrum.SpectrumData.fromCounts(LongArray(1024) { counts[it] * 10 }, 600.0, cal)
        val a = Catalogue.spectrumCurve(short)!!
        val b = Catalogue.spectrumCurve(long)!!
        assertThat(a.values.sum()).isWithin(1e-4f).of(1f)
        assertThat(b.values.sum()).isWithin(1e-4f).of(1f)
        for (i in a.values.indices) assertThat(a.values[i]).isWithin(1e-5f).of(b.values[i])
        // The peak sits at 200-210 channels = 600-630 keV, bin width 25 keV.
        assertThat(a.values.indices.maxByOrNull { a.values[it] }).isIn(23..25)
    }

    @Test fun spectrumWithoutEnergyScaleOrCountsHasNoCurve() {
        val flat = app.fieldtick.signal.spectrum.SpectrumData.fromCounts(LongArray(64), 10.0, app.fieldtick.signal.spectrum.EnergyCalibration(0.0, 3.0, 0.0))
        assertThat(Catalogue.spectrumCurve(flat)).isNull()
    }

    // ---- large collections ---------------------------------------------------------------------

    @Test fun fiveThousandRocksArrangeQuickly() {
        val chains = listOf(u, th, k, ut, null)
        val sites = listOf("Jáchymov", "Příbram", "Krásno", "Smolník", "")
        val big = (1L..5000L).map { i -> item(i, "Rock $i", net = (i % 97) / 10.0, hint = chains[(i % 5).toInt()], site = sites[(i % 5).toInt()], photo = i % 3 == 0L) }
        // Warm up, then measure the whole filter + sort + group pass the screen does on every change.
        Catalogue.arrange(big, CatalogueControls())
        val ms = measureNanoTime {
            Catalogue.arrange(big, CatalogueControls(CatalogueFilter(query = "rock 4", chains = setOf(CatalogueChain.URANIUM, CatalogueChain.THORIUM)), CatalogueSort.SCORE, CatalogueGroup.SITE))
            Catalogue.arrange(big, CatalogueControls(CatalogueFilter(withPhotoOnly = true), CatalogueSort.NAME, CatalogueGroup.CHAIN))
        } / 1_000_000
        assertThat(ms).isLessThan(1500L)
        assertThat(Catalogue.arrange(big, CatalogueControls()).sumOf { it.items.size }).isEqualTo(5000)
    }
}
