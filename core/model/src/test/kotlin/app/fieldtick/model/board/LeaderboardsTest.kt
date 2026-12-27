package app.fieldtick.model.board

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class LeaderboardsTest {
    private fun member(k: String, name: String = k, detector: Boolean = true, me: Boolean = false) = ArchivedMember(k, name, 0xFF000000.toInt(), detector, me)
    private fun find(id: String, who: String, ratio: Int?, dose: Long, t: Long = 0) = ArchivedFind(id, who, t, null, null, "find $id", dose, ratio)
    private fun archive(
        key: String, start: Long, members: List<ArchivedMember>, finds: List<ArchivedFind> = emptyList(),
        tracks: List<ArchivedTrack> = emptyList(), cov: List<ArchivedCoverage> = emptyList(), priv: List<ArchivedFind> = emptyList(),
    ) = OutingArchive(key, "g", "Group", "Outing $key", start, start + 1000, 0, members, finds, tracks, cov, priv)

    @Test fun anExportShowsOnlyPublicFindsByNameAndNumberButStillCountsEveryFind() {
        val me = member("me", me = true)
        val jana = member("jana").copy(allowsPublicSharing = true)
        val petr = member("petr").copy(allowsPublicSharing = false)
        val a = archive(
            "o", 1, listOf(me, jana, petr),
            listOf(
                find("j-pub", "jana", 2000, 300).copy(publishable = true),
                find("j-grp", "jana", 9000, 9000).copy(publishable = false), // her best, but kept to the group
                find("p-pub", "petr", 8000, 8000).copy(publishable = true), // Petr does not allow public sharing
                find("m-grp", "me", 7000, 7000).copy(publishable = false), // my own finds follow their own level
                find("m-pub", "me", 1000, 100).copy(publishable = true),
            ),
        )
        val rule = { f: ArchivedFind, m: ArchivedMember -> f.publishable && (m.isMe || m.allowsPublicSharing) }
        val screen = Leaderboards.compute(listOf(a))
        assertThat(screen.findsLeftOut).isEqualTo(0)
        assertThat(screen.board(BoardKind.HOTTEST)!!.ranked.first().findUuid).isEqualTo("j-grp") // on screen: everything shared
        val export = Leaderboards.compute(listOf(a), publicFind = rule)
        assertThat(export.findsLeftOut).isEqualTo(3)
        val shown = export.boards.flatMap { it.entries }
        assertThat(shown.mapNotNull { it.findUuid }.toSet()).containsExactly("j-pub", "m-pub")
        assertThat(shown.mapNotNull { it.findName }.toSet()).containsExactly("find j-pub", "find m-pub")
        val hot = export.board(BoardKind.HOTTEST)!!.entries.associateBy { it.memberKey }
        assertThat(hot.getValue("jana").value).isEqualTo(0.3)
        assertThat(hot.getValue("petr").rank).isNull()
        assertThat(hot.getValue("petr").unranked).isEqualTo(Unranked.NOT_PUBLIC)
        assertThat(hot.getValue("petr").value).isNull()
        assertThat(hot.getValue("petr").doseMicroSvH).isNull()
        assertThat(export.board(BoardKind.FAIR)!!.entries.single { it.memberKey == "me" }.value).isEqualTo(1.0)
        // counts stay complete
        val finds = export.board(BoardKind.FINDS)!!.entries.associateBy { it.memberKey }
        assertThat(finds.getValue("jana").value).isEqualTo(2.0)
        assertThat(finds.getValue("petr").value).isEqualTo(1.0)
        assertThat(finds.getValue("me").value).isEqualTo(2.0)
        // and the CSV carries no hidden name or dose, plus the note
        val csv = LeaderboardCsv.render(export, "T", "3 finds left out")
        assertThat(csv).doesNotContain("find j-grp")
        assertThat(csv).doesNotContain("find p-pub")
        assertThat(csv).doesNotContain("find m-grp")
        assertThat(csv).doesNotContain("9.000")
        assertThat(csv).doesNotContain("8.000")
        assertThat(csv).contains("# 3 finds left out")
    }

    @Test fun fairBoardRanksByRatioNotByDoseRate() {
        // Ana's detector reads high in absolute terms (dose) but her background is high too: ratio decides.
        val a = archive("o1", 1, listOf(member("ana"), member("bob")), listOf(find("f1", "ana", 2000, 900), find("f2", "bob", 5000, 300)))
        val e = Leaderboards.compute(listOf(a)).board(BoardKind.FAIR)!!.entries
        assertThat(e.map { it.memberKey }).containsExactly("bob", "ana").inOrder()
        assertThat(e.map { it.rank }).containsExactly(1, 2).inOrder()
        assertThat(e[0].value).isEqualTo(5.0)
        assertThat(e[0].findUuid).isEqualTo("f2")
    }

    @Test fun tiesShareARankAndTheNextRankSkips() {
        val a = archive("o", 1, listOf(member("a"), member("b"), member("c")), listOf(find("1", "a", 3000, 10), find("2", "b", 3000, 20), find("3", "c", 1000, 5)))
        val e = Leaderboards.compute(listOf(a)).board(BoardKind.FAIR)!!.entries
        assertThat(e.map { it.rank }).containsExactly(1, 1, 3).inOrder()
        // within a tie: the higher dose rate first
        assertThat(e.map { it.memberKey }.take(2)).containsExactly("b", "a").inOrder()
    }

    @Test fun membersWithoutDetectorOrReadingAreListedButUnranked() {
        val a = archive(
            "o", 1, listOf(member("det"), member("nodet", detector = false), member("idle"), member("nobg")),
            listOf(find("1", "det", 1500, 100), find("2", "nobg", null, 80)),
        )
        val set = Leaderboards.compute(listOf(a))
        val fair = set.board(BoardKind.FAIR)!!.entries.associateBy { it.memberKey }
        assertThat(fair.getValue("det").rank).isEqualTo(1)
        assertThat(fair.getValue("nodet").unranked).isEqualTo(Unranked.NO_DETECTOR)
        assertThat(fair.getValue("idle").unranked).isEqualTo(Unranked.NO_FINDS)
        assertThat(fair.getValue("nobg").unranked).isEqualTo(Unranked.NO_READING)
        assertThat(fair.getValue("nobg").rank).isNull()
        // the member with no reading still counts on the finds board and the hottest board
        assertThat(set.board(BoardKind.FINDS)!!.entries.first { it.memberKey == "nobg" }.rank).isEqualTo(1)
        assertThat(set.board(BoardKind.HOTTEST)!!.entries.first { it.memberKey == "nobg" }.value).isEqualTo(0.08)
        // unranked rows come last
        assertThat(set.board(BoardKind.FAIR)!!.entries.takeLast(3).all { it.rank == null }).isTrue()
    }

    @Test fun aMemberWithoutDetectorCanStillWalkAndSeeTheirNameOnTheWalkBoard() {
        val a = archive("o", 1, listOf(member("nodet", detector = false)), tracks = listOf(ArchivedTrack("nodet", 1200.0, 3000, 50, null)))
        val walk = Leaderboards.compute(listOf(a)).board(BoardKind.WALK)!!.entries.single()
        assertThat(walk.rank).isEqualTo(1)
        assertThat(walk.value).isEqualTo(1200.0)
    }

    @Test fun privateFindsOfOthersNeverAppearAndMineOnlyOnScreen() {
        val priv = find("p1", "me", 9000, 9999)
        val a = archive("o", 1, listOf(member("me", me = true), member("fr")), listOf(find("s1", "fr", 2000, 100)), priv = listOf(priv))
        val shared = Leaderboards.compute(listOf(a))
        assertThat(shared.includesPrivate).isFalse()
        assertThat(shared.board(BoardKind.FAIR)!!.entries.first { it.memberKey == "me" }.rank).isNull()

        val mine = Leaderboards.compute(listOf(a), includeViewerPrivate = true)
        assertThat(mine.includesPrivate).isTrue()
        val top = mine.board(BoardKind.FAIR)!!.entries.first()
        assertThat(top.memberKey).isEqualTo("me")
        assertThat(top.privateToMe).isTrue()
        // such a set cannot be exported
        val failed = runCatching { LeaderboardCsv.render(mine) }
        assertThat(failed.isFailure).isTrue()
        // and a private find belonging to someone else's key is ignored even if smuggled in
        val smuggled = a.copy(viewerPrivateFinds = listOf(find("x", "fr", 99000, 1)))
        assertThat(Leaderboards.compute(listOf(smuggled), includeViewerPrivate = true).includesPrivate).isFalse()
    }

    @Test fun groupBoardMergesOutingsAndFiltersByDate() {
        val m = listOf(member("a"), member("b"))
        val o1 = archive("o1", 100, m, listOf(find("1", "a", 2000, 10)), tracks = listOf(ArchivedTrack("a", 500.0, 1, 1, null)), cov = listOf(ArchivedCoverage("a", 10, 100.0)))
        val o2 = archive("o2", 200, m, listOf(find("2", "a", 1500, 10), find("3", "b", 2500, 10)), tracks = listOf(ArchivedTrack("a", 800.0, 1, 1, null)), cov = listOf(ArchivedCoverage("a", 10, 50.0)))
        val all = Leaderboards.compute(listOf(o2, o1))
        assertThat(all.outings).isEqualTo(2)
        assertThat(all.board(BoardKind.FAIR)!!.entries.map { it.memberKey }).containsExactly("b", "a").inOrder()
        assertThat(all.board(BoardKind.FINDS)!!.entries.first { it.memberKey == "a" }.value).isEqualTo(2.0)
        assertThat(all.board(BoardKind.GROUND)!!.entries.first().value).isEqualTo(150.0)
        assertThat(all.board(BoardKind.WALK)!!.entries.first().value).isEqualTo(800.0)
        val onlyFirst = Leaderboards.compute(listOf(o1, o2), fromMs = 0, toMs = 150)
        assertThat(onlyFirst.outings).isEqualTo(1)
        assertThat(onlyFirst.board(BoardKind.FAIR)!!.entries.first().memberKey).isEqualTo("a")
        assertThat(Leaderboards.compute(listOf(o1, o2), fromMs = 1000).isEmpty).isTrue()
    }

    @Test fun newestNameWins() {
        val o1 = archive("o1", 1, listOf(member("a", "Old name")), listOf(find("1", "a", 1000, 1)))
        val o2 = archive("o2", 2, listOf(member("a", "New name")))
        assertThat(Leaderboards.compute(listOf(o1, o2)).board(BoardKind.FAIR)!!.entries.single().name).isEqualTo("New name")
    }

    @Test fun csvQuotesAndNeutralisesFormulas() {
        val a = archive("o", 1, listOf(member("a", "=SUM(A1), \"x\"")), listOf(find("1", "a", 2500, 1234)))
        val csv = LeaderboardCsv.render(Leaderboards.compute(listOf(a)), "Walk")
        val lines = csv.trimEnd().split("\r\n")
        assertThat(lines[0]).isEqualTo("# Walk")
        assertThat(lines[1]).isEqualTo(LeaderboardCsv.HEADER)
        assertThat(lines[2]).isEqualTo("fair,1,\"'=SUM(A1), \"\"x\"\"\",2.50,x_background,find 1,1.234")
        assertThat(csv).doesNotContain("cps")
    }
}
