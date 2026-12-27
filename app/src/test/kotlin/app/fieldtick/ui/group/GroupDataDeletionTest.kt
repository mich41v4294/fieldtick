package app.fieldtick.ui.group

import app.fieldtick.group.GroupId
import app.fieldtick.group.MemberId
import app.fieldtick.group.Outing
import app.fieldtick.group.OutingId
import app.fieldtick.group.OutingState
import app.fieldtick.model.board.ArchiveKeys
import app.fieldtick.model.board.ArchivedFind
import app.fieldtick.model.board.ArchivedMember
import app.fieldtick.model.board.OutingArchive
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Test

/** "Delete friends' data": a crash at any step never leaves friends' exact find positions in the saved results. */
class GroupDataDeletionTest {
    private val group = GroupId("11".repeat(16))
    private val gKey = ArchiveKeys.group(group.hex)
    private val ended = Outing(OutingId("22".repeat(16)), group, "Walk", 1_000, 2_000, MemberId.of(ByteArray(16) { 1 }), 1, OutingState.ENDED)
    private val running = Outing(OutingId("33".repeat(16)), group, "Now", 3_000, null, MemberId.of(ByteArray(16) { 1 }), 1, OutingState.ACTIVE)

    private fun archive(outing: Outing) = OutingArchive(
        ArchiveKeys.outing(outing.id.hex), gKey, "G", outing.name, outing.startMs, null, 0,
        listOf(ArchivedMember("me", "Alex", 1, true, isMe = true), ArchivedMember("jana", "Jana", 2, true, isMe = false)),
        listOf(
            ArchivedFind("u1", "me", 1, 500_000_000, 140_000_000, "mine", 1_000, null),
            ArchivedFind("u2", "jana", 1, 500_100_000, 140_100_000, "hers", 2_000, null),
        ),
        emptyList(), emptyList(),
    )

    private fun friendsPositions(store: Map<String, OutingArchive>) = store.values.flatMap { a -> a.finds.filter { it.memberKey == "jana" && it.latE7 != null } }

    @Test fun aCrashAtTheEngineDeleteLeavesNoFriendsPositionsBehind() = runBlocking {
        val store = LinkedHashMap<String, OutingArchive>()
        store[ArchiveKeys.outing(ended.id.hex)] = archive(ended)
        var deleted = false
        val crash = runCatching {
            GroupDataDeletion.run(
                group, listOf(ended, running),
                hasArchive = { o -> store.containsKey(ArchiveKeys.outing(o.id.hex)) },
                build = { o -> archive(o) },
                archivesOfGroup = { k -> store.values.filter { it.groupKey == k } },
                save = { store[it.outingKey] = it },
                deleteEngineData = { error("process killed") },
                forgetPrefs = { deleted = true },
            )
        }
        assertThat(crash.isFailure).isTrue()
        assertThat(store).hasSize(2) // the running outing's results were saved too
        assertThat(friendsPositions(store)).isEmpty()
        // my own find keeps its position
        assertThat(store.values.flatMap { it.finds }.filter { it.memberKey == "me" }.all { it.latE7 != null }).isTrue()
        assertThat(deleted).isFalse()
    }

    @Test fun theEngineDeleteRunsLastAndOnlyOnce() = runBlocking {
        val order = ArrayList<String>()
        GroupDataDeletion.run(
            group, listOf(running),
            hasArchive = { false }, build = { archive(it) }, archivesOfGroup = { emptyList() },
            save = { order += "save" }, deleteEngineData = { order += "delete" }, forgetPrefs = { order += "prefs" },
            unlinkAreas = { order += "areas" },
        )
        assertThat(order).containsExactly("save", "areas", "delete", "prefs").inOrder()
    }
}
