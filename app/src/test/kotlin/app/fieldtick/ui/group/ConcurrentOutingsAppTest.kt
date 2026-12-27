package app.fieldtick.ui.group

import app.fieldtick.group.FindSnapshot
import app.fieldtick.group.GroupId
import app.fieldtick.group.Outing
import app.fieldtick.group.OutingState
import app.fieldtick.group.Scenario
import app.fieldtick.group.SimNetwork
import app.fieldtick.group.SimNode
import app.fieldtick.model.board.BoardKind
import app.fieldtick.model.board.Leaderboards
import app.fieldtick.model.board.OutingArchive
import app.fieldtick.ui.records.GroupRecordsMapper
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.flow.first
import org.junit.Before
import org.junit.Test

/**
 * A split group (the owner's question, round 2): two parts each run an outing at the same time in different places, with the REAL
 * engine on a simulated network. Records (the Group chip, the session's group block, my session link) and the per-outing and
 * per-group leaderboards must keep the two outings apart, on the phones of both parts and on a phone that stayed home.
 */
class ConcurrentOutingsAppTest {
    private lateinit var net: SimNetwork
    private lateinit var a: SimNode // Alex, organizer, North
    private lateinit var b: SimNode // Jana, North
    private lateinit var c: SimNode // Petr, starts South
    private lateinit var d: SimNode // Eva, South
    private lateinit var h: SimNode // Tomas, at home
    private lateinit var group: app.fieldtick.group.Group
    private val g: GroupId get() = group.id
    private lateinit var north: Outing
    private lateinit var south: Outing

    private fun find(n: SimNode, i: Int, name: String) =
        n.feed.onFind(FindSnapshot("c0c0c0c0-0000-4000-8000-%012d".format(i), net.wallNow(n.skewMs), 50.0, 14.0, 5f, name, "", 500, 100, 2.0, 2))

    private fun knows(n: SimNode, o: Outing) = n.exec { n.store.outings(g) }.any { it.id == o.id }

    @Before fun setUp() {
        net = SimNetwork(7_301)
        a = net.node("a"); b = net.node("b"); c = net.node("c"); d = net.node("d"); h = net.node("h")
        val all = listOf(a, b, c, d, h)
        Scenario.linkAll(net, all)
        group = Scenario.formGroup(net, a, listOf(b, c, d, h))
        for (n in all) n.repo.setControlSyncWanted(true)
        check(net.settle(g))
        net.partition(setOf(a, b), setOf(c, d), setOf(h))
        net.advance(60_000)
        north = a.exec { a.repo.startOuting(g, "North").also { a.repo.joinOuting(it.id, "sess-a") } }
        south = c.exec { c.repo.startOuting(g, "South").also { c.repo.joinOuting(it.id, "sess-c") } }
        check(net.until(600_000) { knows(b, north) && knows(d, south) })
        b.exec { b.repo.joinOuting(north.id, "sess-b") }
        d.exec { d.repo.joinOuting(south.id, "sess-d") }
        for ((i, n) in listOf(a, b, c, d).withIndex()) {
            n.walk(Scenario.straight(net, (if (n == a || n == b) 50.0 else 49.0) + i * 0.001, 14.0, 12), 10_000)
            find(n, i, "${n.name}-find")
        }
        net.advance(180_000)
        // they meet again while both outings still run
        net.healAll()
        check(net.until(900_000) { listOf(a, b, c, d, h).all { n -> knows(n, north) && knows(n, south) } })
        check(net.settle(g, maxMs = 1_800_000))
    }

    private fun snapshot(n: SimNode, o: Outing) = n.exec { n.repo.outing(o.id).first() }

    @Test fun recordsKeepTheTwoRunningOutingsApart() {
        for (n in listOf(a, c, h)) {
            val summary = n.repo.groups.value.single()
            assertWithMessage("${n.name} running").that(summary.runningOutings.map { it.id }).containsExactly(north.id, south.id)
            // both outings get their Group chip, also the one this phone does not take part in
            assertWithMessage("${n.name} chips").that(GroupRecordsMapper.chips(n.repo.groups.value).keys).containsAtLeast(north.id.hex, south.id.hex)
            for ((o, team) in listOf(north to setOf("Alex", "Jana"), south to setOf("Petr", "Eva"))) {
                val ui = GroupRecordsMapper.outing(snapshot(n, o), n.repo.groups.value)
                assertWithMessage("${n.name} ${o.name} people").that(ui.members.filter { !it.isMe || it.points > 0 }.map { it.name }.toSet()).isEqualTo(team)
                assertWithMessage("${n.name} ${o.name} finds").that(ui.finds.map { it.memberName }.toSet()).isEqualTo(team)
                assertThat(ui.outingName).isEqualTo(o.name)
            }
        }
        // my session is linked to my own outing only
        fun linked(n: SimNode) = n.repo.groups.value.single().let { s -> (s.runningOutings + s.pastOutings).associate { it.id to it.mySessionUuid } }
        assertThat(linked(a)).containsExactly(north.id, "sess-a", south.id, null)
        assertThat(linked(d)).containsExactly(north.id, null, south.id, "sess-d")
        assertThat(linked(h).values.filterNotNull()).isEmpty()
    }

    @Test fun eachMemberHasItsOwnColourInRecords() {
        val ui = GroupRecordsMapper.outing(snapshot(h, north), h.repo.groups.value)
        val colours = ui.members.map { it.colourArgb } + GroupRecordsMapper.outing(snapshot(h, south), h.repo.groups.value).members.map { it.colourArgb }
        val byName = (ui.members + GroupRecordsMapper.outing(snapshot(h, south), h.repo.groups.value).members).associate { it.name to it.colourArgb }
        assertThat(byName.values.toSet()).hasSize(byName.size)
        assertThat(colours).isNotEmpty()
        // the same colours on another phone
        val onA = (GroupRecordsMapper.outing(snapshot(a, north), a.repo.groups.value).members + GroupRecordsMapper.outing(snapshot(a, south), a.repo.groups.value).members)
            .associate { it.name to it.colourArgb }
        for ((name, c) in onA) if (name in byName) assertWithMessage(name).that(c).isEqualTo(byName[name])
    }

    @Test fun perOutingAndPerGroupLeaderboardsKeepTheOutingsApart() {
        // the leaderboard source and the archive keeper see both running outings, not only the one this phone is on
        assertThat(h.repo.groups.value.single().allOutings().map { it.id }).containsAtLeast(north.id, south.id)
        for (n in listOf(a, b, c, d)) n.exec { n.repo.leaveOuting(if (n == a || n == b) north.id else south.id) }
        check(net.until(900_000) { listOf(a, c, h).all { n -> n.repo.groups.value.single().pastOutings.count { it.state == OutingState.ENDED } == 2 } })
        for (n in listOf(a, c, h)) {
            val summary = n.repo.groups.value.single()
            val builder = GroupArchiveBuilder(n.repo, coverageOf = { emptyMap() }, viewerFinds = { emptyList() })
            val archives: Map<String, OutingArchive> = listOf(north, south).associate { o ->
                o.name to n.exec { builder.build(summary, summary.pastOutings.single { it.id == o.id }, withViewer = false) }!!
            }
            fun finds(set: app.fieldtick.model.board.BoardSet) =
                set.board(BoardKind.FINDS)!!.ranked.associate { it.name to it.value }
            assertWithMessage("${n.name} North").that(finds(Leaderboards.compute(listOf(archives.getValue("North"))))).containsExactly("Alex", 1.0, "Jana", 1.0)
            assertWithMessage("${n.name} South").that(finds(Leaderboards.compute(listOf(archives.getValue("South"))))).containsExactly("Petr", 1.0, "Eva", 1.0)
            val group = Leaderboards.compute(archives.values.toList())
            assertWithMessage("${n.name} group").that(finds(group)).containsExactly("Alex", 1.0, "Jana", 1.0, "Petr", 1.0, "Eva", 1.0)
            assertThat(group.outings).isEqualTo(2)
            // one colour per member across both outings
            val colours = archives.values.flatMap { it.members }.groupBy { it.key }.mapValues { (_, ms) -> ms.map { it.colourArgb }.toSet() }
            assertWithMessage("${n.name} colour per member").that(colours.values.all { it.size == 1 }).isTrue()
            assertWithMessage("${n.name} distinct colours").that(colours.values.map { it.single() }.toSet()).hasSize(colours.size)
        }
        assertThat(net.errors).isEmpty()
    }
}
