package app.fieldtick.ui.group

import app.fieldtick.data.db.Find
import app.fieldtick.group.FindSnapshot
import app.fieldtick.group.GroupFeed
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Test
import java.lang.reflect.Proxy

class GroupFindSyncTest {
    private class Calls { val edited = ArrayList<FindSnapshot>(); val deleted = ArrayList<String>() }

    private fun feed(c: Calls): GroupFeed = Proxy.newProxyInstance(GroupFeed::class.java.classLoader, arrayOf(GroupFeed::class.java)) { _, m, a ->
        when (m.name) {
            "onFindEdited" -> c.edited += a[0] as FindSnapshot
            "onFindDeleted" -> c.deleted += a[0] as String
        }
        null
    } as GroupFeed

    private fun sync(c: Calls, vararg rows: Find) =
        GroupFindSync({ feed(c) }, { id -> rows.firstOrNull { it.id == id } }, CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined)

    @Test fun editsAreForwardedWithTheCurrentLevel() {
        val c = Calls()
        sync(c, Find(id = 1, uuid = "a", wallMs = 1, isPrivate = true, shareWithGroup = true), Find(id = 2, uuid = "b", wallMs = 1, isPrivate = true))
            .changed(listOf(1, 2, 3))
        assertThat(c.edited.map { it.uuid to it.isPrivate }).containsExactly("a" to false, "b" to true).inOrder()
    }

    @Test fun onlyPublicFindsArePublishableAndOnlyAChosenLevelIsExplicit() {
        val c = Calls()
        val rows = arrayOf(
            Find(id = 1, uuid = "pub", wallMs = 1, isPrivate = false),
            Find(id = 2, uuid = "grp", wallMs = 1, isPrivate = true, shareWithGroup = true),
            Find(id = 3, uuid = "prv", wallMs = 1, isPrivate = true),
        )
        sync(c, *rows).changed(listOf(1, 2, 3))
        assertThat(c.edited.map { Triple(it.uuid, it.publishable, it.isPrivate) })
            .containsExactly(Triple("pub", true, false), Triple("grp", false, false), Triple("prv", false, true)).inOrder()
        assertThat(c.edited.none { it.shareExplicitly }).isTrue() // a rename, a note, a photo
        c.edited.clear()
        sync(c, *rows).changed(listOf(2L), visibilityChosen = true) // the user picked Group
        assertThat(c.edited.single().shareExplicitly).isTrue()
        assertThat(GroupFeedSink.snapshot(rows[0]).publishable).isTrue()
        assertThat(GroupFeedSink.snapshot(rows[1]).publishable).isFalse()
    }

    @Test fun findsFromBeforeTheOutingAreTheOlderOnesNotYetShared() = kotlinx.coroutines.runBlocking {
        val start = 10_000_000_000L
        val rows = arrayOf(
            Find(id = 1, uuid = "old", wallMs = start - 2 * 3_600_000L),
            Find(id = 2, uuid = "old-shared", wallMs = start - 2 * 3_600_000L),
            Find(id = 3, uuid = "new", wallMs = start + 60_000),
            Find(id = 4, uuid = "skewed", wallMs = start - 60_000L), // within the clock-skew allowance (core FindSharing: 2 min since E2E-13)
            Find(id = 5, uuid = "kept", wallMs = 1, originTripUuid = "group:abc"),
        )
        val sync = GroupFindSync({ null }, { id -> rows.firstOrNull { it.id == id } }, CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined,
            outing = { GroupFindSync.OutingWindow(start, setOf("old-shared")) })
        assertThat(sync.findsFromBeforeOuting(listOf(1L, 2L, 3L, 4L, 5L, 99L))).containsExactly(1L)
        // the starter's clock runs 10 min ahead of mine: a find 9 min before the start (on their clock) was made during the outing
        val ahead = GroupFindSync({ null }, { id -> rows.firstOrNull { it.id == id } }, CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined,
            outing = { GroupFindSync.OutingWindow(start + 10 * 60_000L, emptySet(), starterAheadMs = 10 * 60_000L) })
        assertThat(ahead.findsFromBeforeOuting(listOf(1L, 3L, 4L))).containsExactly(1L)
        // not in an outing: nothing to ask
        val idle = GroupFindSync({ null }, { id -> rows.firstOrNull { it.id == id } }, CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined)
        assertThat(idle.findsFromBeforeOuting(listOf(1L))).isEmpty()
    }

    /** G-10: while a new find's first send is held, a rename or photo waits for it; an explicit level choice ends the hold. */
    @Test fun editsOfAHeldFindWaitAndALevelChoiceEndsTheHold() {
        val c = Calls()
        val held = mutableSetOf(1L)
        val rows = listOf(Find(id = 1, uuid = "a", wallMs = 1, isPrivate = true, shareWithGroup = true))
        val sync = GroupFindSync(
            { feed(c) }, { id -> rows.firstOrNull { it.id == id } }, CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined,
            held = { it in held }, endHold = { held.remove(it) },
        )
        sync.changed(1) // a rename or a photo: goes out with the find when the hold ends
        assertThat(c.edited).isEmpty()
        assertThat(held).containsExactly(1L)
        sync.changed(1, visibilityChosen = true) // the user picked the level: no longer held, the choice is forwarded
        assertThat(held).isEmpty()
        assertThat(c.edited.map { it.uuid to it.shareExplicitly }).containsExactly("a" to true)
        sync.changed(1) // later edits go as before
        assertThat(c.edited).hasSize(2)
    }

    @Test fun aKeptFriendFindIsNeverForwarded() {
        val c = Calls()
        sync(c, Find(id = 1, uuid = "a", wallMs = 1, originTripUuid = "group:abc")).changed(1)
        assertThat(c.edited).isEmpty()
    }

    @Test fun deletesAreForwardedAndNoFeedIsHarmless() {
        val c = Calls()
        sync(c).deleted("zz")
        assertThat(c.deleted).containsExactly("zz")
        GroupFindSync({ null }, { null }, CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined).apply { changed(1); deleted("x") }
    }
}
