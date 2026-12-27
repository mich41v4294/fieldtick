package app.fieldtick.groupui

import app.fieldtick.groupui.port.LeaderboardSource
import app.fieldtick.groupui.vm.BoardScope
import app.fieldtick.groupui.vm.LeaderboardViewModel
import app.fieldtick.groupui.vm.RangePreset
import app.fieldtick.model.board.ArchivedFind
import app.fieldtick.model.board.ArchivedMember
import app.fieldtick.model.board.BoardKind
import app.fieldtick.model.board.OutingArchive
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.plus
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LeaderboardViewModelTest {
    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @After fun tearDown() = Dispatchers.resetMain()

    private val day = 24L * 3_600_000
    private val now = 100 * day

    private fun archive(key: String, start: Long, vararg finds: ArchivedFind, ended: Boolean = true, priv: List<ArchivedFind> = emptyList()) = OutingArchive(
        key, "grp", "Friends", "Outing $key", start, if (ended) start + 1000 else null, 0,
        listOf(ArchivedMember("a", "Ana", 0xFF112233.toInt(), true, true), ArchivedMember("b", "Bob", 0xFF445566.toInt(), true, false)),
        finds.toList(), emptyList(), emptyList(), priv,
    )

    private fun f(id: String, who: String, ratio: Int) = ArchivedFind(id, who, 0, null, null, id, 500, ratio)

    private fun source(vararg a: OutingArchive) = object : LeaderboardSource {
        val all = MutableStateFlow(a.toList())
        override fun archives(): Flow<List<OutingArchive>> = all
        override suspend fun saveResults(outingKey: String) = outingKey == "o2"
    }

    private fun kotlinx.coroutines.test.TestScope.unconfined() = backgroundScope + UnconfinedTestDispatcher(testScheduler)

    @Test fun `the export shows a friend's find by name and numbers only when it is public and the friend allows it`() = runTest {
        val members = listOf(
            ArchivedMember("a", "Ana", 0xFF112233.toInt(), true, true),
            ArchivedMember("b", "Bob", 0xFF445566.toInt(), true, false, allowsPublicSharing = true),
        )
        val o = OutingArchive(
            "o1", "grp", "Friends", "Walk", 10 * day, 10 * day + 1000, 0, members,
            listOf(f("bob-group", "b", 9000), f("bob-public", "b", 2000).copy(publishable = true), f("ana-public", "a", 1000).copy(publishable = true)),
            emptyList(), emptyList(),
        )
        val vm = LeaderboardViewModel(source(o), "grp", "o1", { now })
        vm.state.launchIn(unconfined())
        // on screen: everything the group shared
        assertThat(vm.state.value.set!!.board(BoardKind.FAIR)!!.entries.first().findUuid).isEqualTo("bob-group")
        val e = vm.exportable()!!
        assertThat(e.set.findsLeftOut).isEqualTo(1)
        assertThat(e.set.boards.flatMap { it.entries }.mapNotNull { it.findUuid }.toSet()).containsExactly("bob-public", "ana-public")
        assertThat(e.set.board(BoardKind.FINDS)!!.entries.first { it.memberKey == "b" }.value).isEqualTo(2.0)
    }

    /**
     * e2e round 2: the export used the public-sharing flag saved when the outing ended. A friend who allowed public sharing afterwards
     * stayed left out (until "Save results now"), and one who withdrew it would have stayed in. The consent that holds now decides.
     */
    @Test fun `the export applies the friend's public sharing consent as it is now, both ways`() = runTest {
        for ((saved, nowAllows) in listOf(false to true, true to false)) {
            val members = listOf(
                ArchivedMember("a", "Ana", 0xFF112233.toInt(), true, true),
                ArchivedMember("b", "Bob", 0xFF445566.toInt(), true, false, allowsPublicSharing = saved),
            )
            val o = OutingArchive(
                "o1", "grp", "Friends", "Walk", 10 * day, 10 * day + 1000, 0, members,
                listOf(f("bob-public", "b", 2000).copy(publishable = true)), emptyList(), emptyList(),
            )
            val src = object : LeaderboardSource {
                override fun archives(): Flow<List<OutingArchive>> = MutableStateFlow(listOf(o))
                override fun publicConsent(): Flow<Map<String, Map<String, Boolean>>> = MutableStateFlow(mapOf("grp" to mapOf("b" to nowAllows)))
            }
            val vm = LeaderboardViewModel(src, "grp", "o1", { now })
            vm.state.launchIn(unconfined())
            val named = vm.exportable()!!.set.boards.flatMap { it.entries }.mapNotNull { it.findUuid }.toSet()
            if (nowAllows) assertThat(named).contains("bob-public") else assertThat(named).doesNotContain("bob-public")
            assertThat(vm.exportable()!!.set.findsLeftOut).isEqualTo(if (nowAllows) 0 else 1)
        }
    }

    @Test fun `a member the roster no longer lists keeps the consent saved with the results`() = runTest {
        val members = listOf(ArchivedMember("a", "Ana", 0xFF112233.toInt(), true, true), ArchivedMember("b", "Bob", 0xFF445566.toInt(), true, false, allowsPublicSharing = true))
        val o = OutingArchive("o1", "grp", "Friends", "Walk", 10 * day, 10 * day + 1000, 0, members, listOf(f("bob-public", "b", 2000).copy(publishable = true)), emptyList(), emptyList())
        val src = object : LeaderboardSource {
            override fun archives(): Flow<List<OutingArchive>> = MutableStateFlow(listOf(o))
            override fun publicConsent(): Flow<Map<String, Map<String, Boolean>>> = MutableStateFlow(mapOf("other" to mapOf("x" to false)))
        }
        val vm = LeaderboardViewModel(src, "grp", "o1", { now })
        vm.state.launchIn(unconfined())
        assertThat(vm.exportable()!!.set.boards.flatMap { it.entries }.mapNotNull { it.findUuid }).contains("bob-public")
    }

    @Test fun `outing scope shows one outing and can switch to the whole group with a date range`() = runTest {
        val vm = LeaderboardViewModel(source(archive("o1", 10 * day, f("1", "a", 2000)), archive("o2", 90 * day, f("2", "b", 3000))), "grp", "o2", { now })
        vm.state.launchIn(unconfined())
        assertThat(vm.state.value.scope).isEqualTo(BoardScope.OUTING)
        assertThat(vm.state.value.canSwitchScope).isTrue()
        assertThat(vm.state.value.set!!.outings).isEqualTo(1)
        assertThat(vm.state.value.set!!.board(BoardKind.FAIR)!!.entries.first().name).isEqualTo("Bob")

        vm.selectScope(BoardScope.GROUP)
        assertThat(vm.state.value.set!!.outings).isEqualTo(2)
        vm.selectRange(RangePreset.LAST_30)
        assertThat(vm.state.value.set!!.outings).isEqualTo(1)
        assertThat(vm.state.value.outings.map { it.key }).containsExactly("o2")
        vm.openOuting("o1")
        assertThat(vm.state.value.scope).isEqualTo(BoardScope.OUTING)
        assertThat(vm.state.value.outingName).isEqualTo("Outing o1")
    }

    @Test fun `an unknown outing is reported and a running one is flagged`() = runTest {
        val missing = LeaderboardViewModel(source(), null, "nope", { now })
        missing.state.launchIn(unconfined())
        assertThat(missing.state.value.notFound).isTrue()
        val running = LeaderboardViewModel(source(archive("o3", 99 * day, ended = false)), null, "o3", { now })
        running.state.launchIn(unconfined())
        assertThat(running.state.value.running).isTrue()
        assertThat(running.state.value.groupName).isEqualTo("Friends")
    }

    @Test fun `my private finds show on screen but never in the export`() = runTest {
        val secret = f("p", "a", 9000)
        val vm = LeaderboardViewModel(source(archive("o1", 10 * day, f("1", "b", 2000), priv = listOf(secret))), "grp", "o1", { now })
        vm.state.launchIn(unconfined())
        assertThat(vm.state.value.hasPrivate).isTrue()
        assertThat(vm.state.value.set!!.includesPrivate).isTrue()
        assertThat(vm.state.value.set!!.board(BoardKind.FAIR)!!.entries.first().name).isEqualTo("Ana")
        vm.setIncludePrivate(false)
        assertThat(vm.state.value.set!!.includesPrivate).isFalse()
        vm.setIncludePrivate(true)
        val export = vm.exportable()!!
        assertThat(export.set.includesPrivate).isFalse()
        val fair = export.set.board(BoardKind.FAIR)!!.entries
        assertThat(fair.mapNotNull { it.findUuid }).doesNotContain("p")
        assertThat(fair.first { it.name == "Ana" }.rank).isNull()
        // Bob's find is a Group-level find of a member who does not allow public sharing: counted, never named in an export
        assertThat(fair.first { it.name == "Bob" }.unranked).isEqualTo(app.fieldtick.model.board.Unranked.NOT_PUBLIC)
        assertThat(export.set.board(BoardKind.FINDS)!!.entries.first { it.name == "Bob" }.value).isEqualTo(1.0)
    }

    @Test fun `save results asks the source for the outing on screen`() = runTest {
        val vm = LeaderboardViewModel(source(archive("o2", 90 * day, f("2", "b", 3000))), "grp", "o2", { now })
        vm.state.launchIn(unconfined())
        val got = mutableListOf<Any>()
        vm.messages.onEach { got += it }.launchIn(unconfined())
        vm.saveResults()
        assertThat(got).hasSize(1)
    }
}
