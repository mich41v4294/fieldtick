package app.fieldtick.ui.records

import app.fieldtick.R
import app.fieldtick.data.db.FindVisibility
import app.fieldtick.data.db.withVisibility
import app.fieldtick.export.TripArchive
import app.fieldtick.importer.trip.GroupTripExport
import app.fieldtick.importer.trip.GroupTripFind
import app.fieldtick.importer.trip.GroupTripMember
import app.fieldtick.importer.trip.GroupTripPoint
import app.fieldtick.importer.trip.TripGroup
import app.fieldtick.sessions.model.GroupChipUi
import app.fieldtick.sessions.model.GroupFindRecordUi
import app.fieldtick.sessions.model.GroupMemberRecordUi
import app.fieldtick.sessions.model.GroupOutingRecordUi
import app.fieldtick.sessions.model.TripShareOptions
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import org.junit.Test
import java.time.ZoneOffset

/** Records with a fake group port: the chip, the Group section, Keep and the trip file with the other members. */
@OptIn(ExperimentalCoroutinesApi::class)
class GroupRecordsViewModelsTest : RecordsTestBase() {
    private val outingId = "0123456789abcdef0123456789abcdef"
    private val janaFind = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb"

    private class FakeGroup(private val outingId: String) : GroupRecordsSource {
        val ui = MutableStateFlow<GroupOutingRecordUi?>(null)
        var export: GroupTripExport? = null
        val kept = mutableListOf<String>()
        var keepOk = true
        override fun chips(): Flow<Map<String, GroupChipUi>> = ui.map { o -> if (o == null) emptyMap() else mapOf(outingId to GroupChipUi(o.outingName, o.members.size)) }
        override fun outing(outingId: String): Flow<GroupOutingRecordUi?> = ui
        override suspend fun keepFind(findUuid: String): Boolean { kept += findUuid; return keepOk }
        override suspend fun tripExport(outingId: String): GroupTripExport? = export
    }

    private fun outingUi() = GroupOutingRecordUi(
        outingId, "Hřebeny crew", "Sunday walk", T0, null,
        members = listOf(
            GroupMemberRecordUi("a", "Alex", 0xFF1E88E5.toInt(), true, 812.0, 0.4, 3_600_000, 120, true),
            GroupMemberRecordUi("b", "Jana", 0xFF43A047.toInt(), false, 700.0, 2.5, 3_000_000, 90, false),
        ),
        finds = listOf(GroupFindRecordUi(janaFind, "Jana", 0xFF43A047.toInt(), false, "Fluorite", 12.5, T0 + 5_000, 50.0, 14.0, false)),
    )

    private fun pts(n: Int, lat: Double) = List(n) { GroupTripPoint(T0 + it * 1000L, lat + it * 1e-4, 14.0, 4.0, 0.5, 20.0) }

    private fun TestScope.seedGroupSession(): Long = store.addSession(session().copy(groupOutingId = outingId), walk())

    @Test fun listShowsTheGroupChipOnlyOnGroupWalks() = test {
        val solo = store.addSession(session("Solo"), walk())
        val grouped = seedGroupSession()
        val fake = FakeGroup(outingId).also { it.ui.value = outingUi() }
        val vm = track(SessionsViewModel(store, files, app, dispatchers, ZoneOffset.UTC, groupRecords = fake)).also { track(it, it.state) }
        advanceUntilIdle()
        val items = vm.state.value.items.associateBy { it.id }
        assertThat(items.getValue(solo).group).isNull()
        assertThat(items.getValue(grouped).group).isEqualTo(GroupChipUi("Sunday walk", 2))
    }

    @Test fun detailCarriesThePeopleFindsAndFriendsFindsOnTheMap() = test {
        val sid = seedGroupSession()
        val fake = FakeGroup(outingId).also { it.ui.value = outingUi() }
        val vm = track(SessionDetailViewModel(sid, store, files, app, dispatchers, ZoneOffset.UTC, clock = { T0 + 100_000 }, groupRecords = fake))
        track(vm, vm.state); track(vm, vm.map)
        advanceUntilIdle()
        val g = vm.state.value.group!!
        assertThat(g.members.map { it.name }).containsExactly("Alex", "Jana").inOrder()
        assertThat(g.incompleteMembers).isEqualTo(1)
        assertThat(vm.state.value.header!!.groupOutingId).isEqualTo(outingId)
        assertThat(vm.map.value.finds.map { it.title }).contains("Jana: Fluorite")
    }

    @Test fun soloWalkHasNoGroupSection() = test {
        val sid = store.addSession(session(), walk())
        val vm = track(SessionDetailViewModel(sid, store, files, app, dispatchers, ZoneOffset.UTC, clock = { T0 + 100_000 }, groupRecords = FakeGroup(outingId)))
        track(vm, vm.state)
        advanceUntilIdle()
        assertThat(vm.state.value.group).isNull()
    }

    @Test fun keepAsksTheGroupAndTellsTheUser() = test {
        val sid = seedGroupSession()
        val fake = FakeGroup(outingId).also { it.ui.value = outingUi() }
        val vm = track(SessionDetailViewModel(sid, store, files, app, dispatchers, ZoneOffset.UTC, clock = { T0 + 100_000 }, groupRecords = fake))
        advanceUntilIdle()
        vm.onKeepGroupFind(janaFind)
        advanceUntilIdle()
        assertThat(fake.kept).containsExactly(janaFind)
        assertThat(lastEffect<RecordsEffect.Message>().res).isEqualTo(R.string.rec_grp_kept)
        fake.keepOk = false
        vm.onKeepGroupFind(janaFind)
        advanceUntilIdle()
        assertThat(lastEffect<RecordsEffect.Message>().res).isEqualTo(R.string.rec_grp_keep_failed)
    }

    @Test fun tripFileOfAGroupOutingHasEveryMemberByNameAndRespectsTheSwitch() = test {
        val sid = seedGroupSession()
        val fake = FakeGroup(outingId).also {
            it.ui.value = outingUi()
            it.export = GroupTripExport(
                outingId, "Sunday walk",
                listOf(GroupTripMember("m-a", "Alex", true, pts(3, 50.0)), GroupTripMember("m-b", "Jana", false, pts(5, 50.01))),
                listOf(GroupTripFind(janaFind, "m-b", "Fluorite", "", T0 + 2_000, 50.0102, 14.0, 4.0, 12.5, 400.0, null)),
            )
        }
        val vm = track(SessionDetailViewModel(sid, store, files, app, dispatchers, ZoneOffset.UTC, clock = { T0 + 100_000 }, groupRecords = fake))
        track(vm, vm.state)
        advanceUntilIdle()

        vm.onShareTrip(TripShareOptions(title = "Sunday", includeGroup = true))
        advanceUntilIdle()
        TripArchive.open(lastEffect<RecordsEffect.ShareFile>().file).use { a ->
            assertThat(a.sessionEntries).hasSize(2)
            assertThat(a.sessionEntries).contains("sessions/${TripGroup.memberSessionUuid(outingId, "m-b")}.json")
            assertThat(a.readTrack("sessions/${TripGroup.memberSessionUuid(outingId, "m-b")}.json").author).isEqualTo("Jana")
            assertThat(a.readFinds().map { it.author }).contains("Jana")
        }

        vm.onShareTrip(TripShareOptions(title = "Solo only", includeGroup = false))
        advanceUntilIdle()
        TripArchive.open(lastEffect<RecordsEffect.ShareFile>().file).use { a -> assertThat(a.sessionEntries).hasSize(1) }
    }

    @Test fun aRoundedTripFileIsPublicAndCarriesOnlyConsentedMembersAndTheirPublicFinds() = test {
        val sid = seedGroupSession()
        val janaGroup = "cccccccc-cccc-4ccc-8ccc-cccccccccccc"
        val petrFind = "dddddddd-dddd-4ddd-8ddd-dddddddddddd"
        val fake = FakeGroup(outingId).also {
            it.ui.value = outingUi()
            it.export = GroupTripExport(
                outingId, "Sunday walk",
                listOf(
                    GroupTripMember("m-a", "Alex", true, pts(3, 50.0)),
                    GroupTripMember("m-b", "Jana", false, pts(5, 50.01), allowsPublicSharing = true),
                    GroupTripMember("m-c", "Petr", false, pts(4, 50.02), allowsPublicSharing = false),
                ),
                listOf(
                    GroupTripFind(janaFind, "m-b", "Fluorite", "", T0 + 2_000, 50.0102, 14.0, 4.0, 12.5, 400.0, null, publishable = true),
                    GroupTripFind(janaGroup, "m-b", "Autunite", "", T0 + 3_000, 50.0103, 14.0, 4.0, 2.5, 100.0, null, publishable = false),
                    GroupTripFind(petrFind, "m-c", "Pitchblende", "", T0 + 4_000, 50.0203, 14.0, 4.0, 30.0, 900.0, null, publishable = true),
                ),
            )
        }
        val vm = track(SessionDetailViewModel(sid, store, files, app, dispatchers, ZoneOffset.UTC, clock = { T0 + 100_000 }, groupRecords = fake))
        track(vm, vm.state)
        advanceUntilIdle()

        // rounded positions ("for wider sharing"): Jana's track and her Public find only
        vm.onShareTrip(TripShareOptions(title = "Wide", includeGroup = true, roundMeters = TripShareOptions.ROUNDED_METERS))
        advanceUntilIdle()
        TripArchive.open(lastEffect<RecordsEffect.ShareFile>().file).use { a ->
            assertThat(a.sessionEntries).contains("sessions/${TripGroup.memberSessionUuid(outingId, "m-b")}.json")
            assertThat(a.sessionEntries).doesNotContain("sessions/${TripGroup.memberSessionUuid(outingId, "m-c")}.json")
            val names = a.readFinds().map { it.name }
            assertThat(names).contains("Fluorite")
            assertThat(names).containsNoneOf("Autunite", "Pitchblende")
        }

        // exact positions (for friends): everyone and every find
        vm.onShareTrip(TripShareOptions(title = "Friends", includeGroup = true))
        advanceUntilIdle()
        TripArchive.open(lastEffect<RecordsEffect.ShareFile>().file).use { a ->
            assertThat(a.sessionEntries).contains("sessions/${TripGroup.memberSessionUuid(outingId, "m-c")}.json")
            assertThat(a.readFinds().map { it.name }).containsAtLeast("Fluorite", "Autunite", "Pitchblende")
        }
    }

    @Test fun thePublicTripFilterKeepsMyOwnPublicFindsAndDropsTracksOfMembersWithoutConsent() {
        val export = GroupTripExport(
            outingId, "x",
            listOf(GroupTripMember("me", "Alex", true, pts(2, 50.0)), GroupTripMember("p", "Petr", false, pts(2, 50.1))),
            listOf(
                GroupTripFind("eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee", "me", "mine public", "", T0, 50.0, 14.0, 1.0, 1.0, 1.0, null, publishable = true),
                GroupTripFind("ffffffff-ffff-4fff-8fff-ffffffffffff", "me", "mine group", "", T0, 50.0, 14.0, 1.0, 1.0, 1.0, null, publishable = false),
            ),
        )
        val pub = GroupShare.tripForDestination(export, publicOnly = true)
        assertThat(pub.members.first { it.id == "p" }.points).isEmpty()
        assertThat(pub.members.first { it.id == "me" }.points).hasSize(2)
        assertThat(pub.finds.map { it.name }).containsExactly("mine public")
        assertThat(GroupShare.tripForDestination(export, publicOnly = false)).isSameInstanceAs(export)
    }

    @Test fun myOwnFindsFollowTheirVisibilityInARoundedTripFile() = test {
        val sid = store.addSession(session(), walk())
        store.addFind(find(sid, "Shareable one").withVisibility(FindVisibility.PUBLIC))
        store.addFind(find(sid, "Group one").withVisibility(FindVisibility.GROUP))
        store.addFind(find(sid, "Private one").withVisibility(FindVisibility.PRIVATE))
        val vm = track(SessionDetailViewModel(sid, store, files, app, dispatchers, ZoneOffset.UTC, clock = { T0 + 100_000 }))
        track(vm, vm.state)
        advanceUntilIdle()
        fun names(options: TripShareOptions): List<String> {
            vm.onShareTrip(options)
            advanceUntilIdle()
            return TripArchive.open(lastEffect<RecordsEffect.ShareFile>().file).use { a -> a.readFinds().map { it.name } }
        }
        val rounded = TripShareOptions(title = "Wide", roundMeters = TripShareOptions.ROUNDED_METERS)
        assertThat(names(rounded)).containsExactly("Shareable one")
        assertThat(names(rounded.copy(includePrivateFinds = true))).containsExactly("Shareable one", "Group one", "Private one")
        // exact positions are for friends: Group finds go in, Private ones only when asked for
        assertThat(names(TripShareOptions(title = "Friends"))).containsExactly("Shareable one", "Group one")
    }
}
