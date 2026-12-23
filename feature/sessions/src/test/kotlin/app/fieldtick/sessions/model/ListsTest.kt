package app.fieldtick.sessions.model

import app.fieldtick.model.AlarmLevel
import app.fieldtick.sessions.fixtures.FakeData
import app.fieldtick.signal.RockComparison
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.util.Locale

class ListsTest {
    private val cs = Locale.forLanguageTag("cs-CZ")
    private val en = Locale.US
    private val zone = FakeData.zone

    @Test fun rockFindHeadlineIsTheRockResultNotThePeak() {
        val f = FakeData.findJachymov // peak 2.35 µSv/h ×16.8 while measuring; rock 1.84 net ×14.1
        assertThat(f.headlineDoseRate).isEqualTo(f.rock!!.netMicroSvH)
        assertThat(f.headlineRatio).isEqualTo(f.rock!!.ratio)
        // No background when the rock was measured: the contact reading, and no ratio.
        val noBg = f.copy(rock = FakeData.rockNoBg)
        assertThat(noBg.headlineDoseRate).isEqualTo(FakeData.rockNoBg.contactMicroSvH)
        assertThat(noBg.headlineRatio).isNull()
        // A dud at background: net 0 ± noise is never headlined as negative.
        val dud = f.copy(rock = f.rock!!.copy(netMicroSvH = -0.02))
        assertThat(dud.headlineDoseRate).isEqualTo(0.0)
        // No rock: the peak.
        val plain = f.copy(rock = null)
        assertThat(plain.headlineDoseRate).isEqualTo(2.35)
        assertThat(plain.headlineRatio).isEqualTo(16.8)
    }

    @Test fun foldStripsDiacritics() {
        assertThat(Lists.fold("Halda Jáchymov – šachta Svornost")).isEqualTo("halda jachymov – sachta svornost")
        assertThat(Lists.fold("ŽÍLA")).isEqualTo("zila")
    }

    @Test fun searchIsDiacriticAndCaseInsensitiveAndMultiTerm() {
        val ids = { q: String -> Lists.filterSessions(FakeData.sessions, q, SessionFilter.ALL, cs, zone).map { it.id } }
        assertThat(ids("jachymov")).containsExactly(1L)
        assertThat(ids("HALDA")).containsExactly(1L, 2L).inOrder()
        assertThat(ids("halda vojna")).containsExactly(2L)
        assertThat(ids("rc-103")).containsExactly(4L)
        assertThat(ids("listopad")).containsExactly(4L, 5L).inOrder() // Czech month name
        assertThat(ids("petrem")).containsExactly(1L) // note
        assertThat(ids("   ")).hasSize(FakeData.sessions.size)
        assertThat(ids("krušné")).isEmpty()
    }

    @Test fun filtersAndOrderActiveFirst() {
        val f = { filter: SessionFilter -> Lists.filterSessions(FakeData.sessions, "", filter, en, zone).map { it.id } }
        assertThat(f(SessionFilter.ALL).first()).isEqualTo(3L) // active
        assertThat(f(SessionFilter.ALL)).containsExactly(3L, 1L, 2L, 4L, 5L, 6L).inOrder()
        assertThat(f(SessionFilter.WITH_FINDS)).containsExactly(1L, 2L, 4L, 5L).inOrder()
        assertThat(f(SessionFilter.ELEVATED)).containsExactly(1L, 2L, 4L, 5L).inOrder()
        assertThat(f(SessionFilter.SHARED)).containsExactly(2L, 6L).inOrder()
    }

    @Test fun groupsByLocalMonth() {
        val sorted = Lists.filterSessions(FakeData.sessions, "", SessionFilter.ALL, cs, zone)
        val sections = Lists.groupByMonth(sorted, cs, zone)
        assertThat(sections.map { it.title }).containsExactly("Prosinec 2026", "Listopad 2026", "Říjen 2026").inOrder()
        assertThat(sections[0].items.map { it.id }).containsExactly(3L, 1L, 2L).inOrder()
        // A walk at 00:30 local on 1 Dec belongs to December even though it is still November in UTC.
        val edge = FakeData.sessions[1].copy(id = 99, startWallMs = FakeData.at(2026, 12, 1, 0, 30))
        assertThat(Lists.groupByMonth(listOf(edge), en, zone).single().title).isEqualTo("December 2026")
    }

    @Test fun findSortsMirrorSqlOrderings() {
        val ids = { o: FindOrder -> Lists.sortFinds(FakeData.finds, o).map { it.id } }
        assertThat(ids(FindOrder.NEWEST)).containsExactly(103L, 101L, 104L, 102L, 105L).inOrder()
        assertThat(ids(FindOrder.PEAK_DOSE)).containsExactly(101L, 103L, 102L, 104L, 105L).inOrder()
        assertThat(ids(FindOrder.RATIO)).containsExactly(101L, 103L, 102L, 104L, 105L).inOrder()
        assertThat(ids(FindOrder.SCORE)).containsExactly(101L, 103L, 102L, 104L, 105L).inOrder()
        val noRatio = FakeData.findQuarry.copy(id = 200, ratio = null, wallMs = Long.MAX_VALUE)
        assertThat(Lists.sortFinds(FakeData.finds + noRatio, FindOrder.RATIO).last().id).isEqualTo(200L)
    }

    @Test fun rockSortsKnownBackgroundFirstAndFiltersSettled() {
        val ids = Lists.sortRocks(FakeData.rocks, RockOrder.SCORE, onlySettled = false).map { it.id }
        assertThat(ids).containsExactly(11L, 13L, 14L, 12L, 15L).inOrder()
        assertThat(Lists.sortRocks(FakeData.rocks, RockOrder.SCORE, onlySettled = true).map { it.id }).containsExactly(11L, 13L, 12L, 15L).inOrder()
        assertThat(Lists.sortRocks(FakeData.rocks, RockOrder.RATIO, false).last().id).isEqualTo(15L)
        assertThat(Lists.sortRocks(FakeData.rocks, RockOrder.NEWEST, false).first().id).isEqualTo(13L)
    }

    @Test fun rockStandardFilterKeepsOnlyCompliantProtocolMeasurements() {
        val ids = Lists.sortRocks(FakeData.rocks, RockOrder.SCORE, onlySettled = false, onlyStandard = true).map { it.id }
        assertThat(ids).containsExactly(11L, 13L).inOrder()
        assertThat(Lists.sortRocks(FakeData.rocks, RockOrder.SCORE, onlySettled = false, onlyStandard = false)).hasSize(5)
    }

    @Test fun standardRocksAreRankedPerGeometry() {
        val outcrop = FakeData.rockVojna.copy(protocolVersion = 1, compliant = true, geometry = "OUTCROP")
        val sections = Lists.rockSections(FakeData.rocks + outcrop.copy(id = 99), RockOrder.SCORE, onlySettled = false, onlyStandard = true)
        assertThat(sections.map { it.geometry }).containsExactly("SPECIMEN", "OUTCROP").inOrder()
        assertThat(sections[0].rocks.map { it.id }).containsExactly(11L, 13L).inOrder()
        assertThat(sections[1].rocks.map { it.id }).containsExactly(99L)
        val all = Lists.rockSections(FakeData.rocks, RockOrder.SCORE, onlySettled = false, onlyStandard = false)
        assertThat(all.single().geometry).isNull()
        assertThat(all.single().rocks).hasSize(5)
    }

    @Test fun barFraction() {
        assertThat(Lists.barFraction(1.0, 2.0)).isEqualTo(0.5f)
        assertThat(Lists.barFraction(-1.0, 2.0)).isEqualTo(0f)
        assertThat(Lists.barFraction(3.0, 2.0)).isEqualTo(1f)
        assertThat(Lists.barFraction(1.0, 0.0)).isEqualTo(0f)
        assertThat(Lists.barFraction(Double.NaN, 1.0)).isEqualTo(0f)
    }

    @Test fun friendsRc110VsRc103AreTooCloseToCall() {
        val c = FindComparator.compare(FakeData.findJachymov, FakeData.findPetr)
        assertThat(c.basis).isEqualTo(ComparisonBasis.ROCK_NET)
        assertThat(c.verdict).isEqualTo(RockComparison.INDISTINGUISHABLE)
        assertThat(c.crossDevice).isTrue()
        assertThat(c.differenceMicroSvH).isWithin(1e-9).of(0.05)
        // Counting σ (0.06, 0.09) plus 15 % calibration systematic each, because the detectors differ.
        assertThat(c.combinedSigma!!).isWithin(1e-3).of(0.400)
        assertThat(c.higher).isEqualTo(1)
    }

    @Test fun crossDeviceSystematicPreventsOverconfidentVerdicts() {
        fun withRock(f: FindItem, net: Double, sigma: Double, model: String) =
            f.copy(deviceModel = model, rock = f.rock!!.copy(netMicroSvH = net, netMicroSvHSigma = sigma, deviceModel = model))
        val a = withRock(FakeData.findJachymov, 2.00, 0.02, "RC-110")
        val b = withRock(FakeData.findPetr, 2.30, 0.04, "RC-103")
        assertThat(FindComparator.compare(a, b).verdict).isEqualTo(RockComparison.INDISTINGUISHABLE)
        // Same model: counting statistics alone decide.
        assertThat(FindComparator.compare(a, b.copy(deviceModel = "RC-110")).verdict).isEqualTo(RockComparison.SECOND_HOTTER)
        // A big difference still wins across devices.
        assertThat(FindComparator.compare(withRock(FakeData.findJachymov, 6.0, 0.1, "RC-110"), b).verdict).isEqualTo(RockComparison.FIRST_HOTTER)
    }

    @Test fun rankingOnlyForFindsWithTheSortKey() {
        assertThat(Lists.isRanked(FakeData.findQuarry, FindOrder.SCORE)).isFalse()
        assertThat(Lists.isRanked(FakeData.findJachymov, FindOrder.SCORE)).isTrue()
        assertThat(Lists.isRanked(FakeData.findQuarry.copy(ratio = null), FindOrder.RATIO)).isFalse()
        assertThat(Lists.isRanked(FakeData.findQuarry, FindOrder.PEAK_DOSE)).isTrue()
        assertThat(Lists.isRanked(FakeData.findQuarry, FindOrder.NEWEST)).isFalse()
    }

    @Test fun decisiveComparisonInBothDirections() {
        val c = FindComparator.compare(FakeData.findVojna, FakeData.findJachymov)
        assertThat(c.verdict).isEqualTo(RockComparison.SECOND_HOTTER)
        assertThat(c.significance!!).isGreaterThan(2.0)
        assertThat(c.factor!!).isLessThan(1.0)
        assertThat(FindComparator.compare(FakeData.findJachymov, FakeData.findVojna).verdict).isEqualTo(RockComparison.FIRST_HOTTER)
    }

    @Test fun peakComparisonGivesNoVerdict() {
        val c = FindComparator.compare(FakeData.findQuarry, FakeData.findSmolnik)
        assertThat(c.basis).isEqualTo(ComparisonBasis.PEAK)
        assertThat(c.verdict).isNull()
        assertThat(c.combinedSigma).isNull()
        assertThat(c.higher).isEqualTo(1)
        // A rock without background also falls back to peaks.
        val noBg = FakeData.findJachymov.copy(rock = FakeData.rockNoBg)
        assertThat(FindComparator.compare(noBg, FakeData.findPetr).basis).isEqualTo(ComparisonBasis.PEAK)
        assertThat(FindComparator.compare(FakeData.findQuarry, FakeData.findQuarry).higher).isEqualTo(0)
    }

    @Test fun sessionItemDerivedValues() {
        val s = FakeData.sessions[1]
        assertThat(s.durationMs).isEqualTo((4 * 60 + 28) * 60_000L)
        assertThat(s.maxRatio!!).isWithin(1e-9).of(2.35 / 0.14)
        assertThat(FakeData.sessions[0].isActive).isTrue()
        assertThat(FakeData.sessions[0].durationMs).isNull()
        assertThat(s.copy(backgroundMicroSvH = 0.0).maxRatio).isNull()
        assertThat(s.level).isEqualTo(AlarmLevel.WARNING)
    }
}
