package app.fieldtick.ui.records

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.data.db.FieldTickDatabase
import app.fieldtick.group.FindSnapshot
import app.fieldtick.group.GroupFindId
import app.fieldtick.group.Scenario
import app.fieldtick.group.SimNetwork
import app.fieldtick.ui.group.GroupFindKeeper
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** "Keep" copies a friend's find into the user's own finds (real group engine, real Room). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class GroupFindKeeperTest {
    private val db = FieldTickDatabase.inMemory(ApplicationProvider.getApplicationContext())
    private val dao = db.findDao()
    private val keeper = GroupFindKeeper(
        idForUuid = { uuid -> dao.idsForUuids(listOf(uuid)).firstOrNull()?.id },
        create = { dao.insert(it.copy(id = 0)) },
    )
    private val uuid = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb"

    @After fun tearDown() = db.close()

    @Test fun keepWritesAPrivateFindWithTheOriginBadgeAndIsIdempotent() {
        val net = SimNetwork(5)
        val a = net.node("a"); val b = net.node("b")
        net.link(a, b)
        val g = Scenario.formGroup(net, a, listOf(b))
        val o = Scenario.outing(net, a, g.id, listOf(b))
        b.feed.onFind(FindSnapshot(uuid, net.wallNow(), 50.0102, 14.0001, 5f, "Fluorite", "yellow vein", 12_500, 400, 3.0, 2))
        net.advance(30_000)
        net.settle(g.id)
        a.engine.findKeeper = keeper

        val id1 = a.exec { a.repo.keepFind(GroupFindId(uuid)) }
        val id2 = a.exec { a.repo.keepFind(GroupFindId(uuid)) }
        assertThat(id2).isEqualTo(id1)

        val find = runBlocking { dao.get(id1)!! }
        assertThat(find.uuid).isEqualTo(uuid)
        assertThat(find.name).isEqualTo("Fluorite")
        assertThat(find.note).isEqualTo("yellow vein")
        assertThat(find.isPrivate).isTrue()
        assertThat(find.sessionId).isNull()
        assertThat(find.peakDoseRate).isWithin(1e-9).of(12.5)
        assertThat(find.ratio).isWithin(1e-9).of(3.0)
        // the owner is recorded with the outing (C2): a public share checks the find still belongs to them
        assertThat(find.originTripUuid).isEqualTo("group:" + o.id.hex + ":" + a.exec { a.repo.outing(o.id).first() }.finds.single { it.findUuid == uuid }.member.hex)
        assertThat(find.originLabel).isEqualTo("Walk · Jana")
        assertThat(find.lat).isWithin(1e-6).of(50.0102)
        assertThat(runBlocking { dao.observeNewest().first() }.count { it.find.uuid == uuid }).isEqualTo(1)

        // the group projection knows it was kept (the Records row shows "Kept")
        val kept = a.exec { a.repo.outing(o.id).first() }.finds.single { it.findUuid == uuid }
        assertThat(kept.savedFindId).isEqualTo(id1)
    }
}
