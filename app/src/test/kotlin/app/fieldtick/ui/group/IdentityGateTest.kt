package app.fieldtick.ui.group

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.data.group.IdentityKeyHolder
import app.fieldtick.data.group.SoftwareFileIdentityBackend
import app.fieldtick.data.group.createGroupCrypto
import app.fieldtick.data.secret.SecretCipher
import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * C5 without an ANR risk: identity access is held back until the start-up check has run, but the main thread never waits for it
 * (Robolectric runs tests on the main looper's thread).
 */
@RunWith(RobolectricTestRunner::class)
class IdentityGateTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()

    /** Plain bytes: the key protection is not what is tested here. */
    private val clear = object : SecretCipher {
        override fun encrypt(plain: ByteArray) = plain.copyOf()
        override fun decrypt(blob: ByteArray) = blob.copyOf()
    }

    private fun holder(): IdentityKeyHolder {
        val dir = File(ctx.cacheDir, "gate-${System.nanoTime()}")
        return IdentityKeyHolder(SoftwareFileIdentityBackend(File(dir, "p.bin"), clear), SoftwareFileIdentityBackend(File(dir, "f.bin"), clear))
    }

    @Test fun theMainThreadNeverWaitsForTheStartCheck() {
        assertThat(Looper.myLooper()).isSameInstanceAs(Looper.getMainLooper())
        val gate = IdentityGate(waitMs = 30_000)
        val h = holder()
        val crypto = createGroupCrypto(ctx, h, gate::beforeIdentity)
        val t0 = System.nanoTime()
        assertThrows(GroupNotReadyException::class.java) { crypto.identity() }
        assertThrows(GroupNotReadyException::class.java) { crypto.sign(byteArrayOf(1)) }
        assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0)).isLessThan(1_000L) // never the 30 s wait
        assertThat(h.loaded).isFalse() // nothing was created or loaded before the check
        gate.open()
        assertThat(crypto.identity().signPub).hasLength(65)
        assertThat(h.loaded).isTrue()
    }

    @Test fun aBackgroundThreadWaitsUntilTheCheckHasRun() {
        val gate = IdentityGate(waitMs = 30_000)
        val h = holder()
        val crypto = createGroupCrypto(ctx, h, gate::beforeIdentity)
        val started = CountDownLatch(1)
        val result = AtomicReference<Any?>()
        val worker = Thread { started.countDown(); result.set(runCatching { crypto.identity() }.fold({ it }, { it })) }
        worker.start()
        started.await()
        Thread.sleep(200)
        assertThat(result.get()).isNull()
        assertThat(h.loaded).isFalse()
        gate.open()
        worker.join(10_000)
        assertThat(result.get()).isInstanceOf(app.fieldtick.group.Identity::class.java)
    }

    @Test fun aBackgroundWaitIsBoundedAndRunningOutIsNotReadyNotAGoAhead() {
        val gate = IdentityGate(waitMs = 50)
        val h = holder()
        val crypto = createGroupCrypto(ctx, h, gate::beforeIdentity)
        val result = AtomicReference<Any?>()
        val t = Thread { result.set(runCatching { crypto.identity() }.fold({ it }, { it })) }
        val t0 = System.nanoTime()
        t.start(); t.join(5_000)
        assertThat(t.isAlive).isFalse()
        assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0)).isLessThan(5_000L)
        // the start-up check never ran: no identity may be loaded or created behind its back
        assertThat(result.get()).isInstanceOf(GroupNotReadyException::class.java)
        assertThat(h.loaded).isFalse()
    }

    @Test fun aGroupActionOnTheMainThreadDuringStartUpIsATryAgainNotACrash() = kotlinx.coroutines.runBlocking {
        // the adapter maps the exception to Failed: the group screens show their "Try again" banner
        val gate = IdentityGate()
        val failing = object : SimpleCore() { override suspend fun createGroup(name: String) = run { gate.beforeIdentity(); error("unreachable") } }
        val r = CoreGroupUiRepository(failing, kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined), kotlinx.coroutines.flow.flowOf(emptyList()), actionDispatcher = kotlinx.coroutines.Dispatchers.Unconfined)
            .createGroup("Walkers", "Alex", 1)
        assertThat(r).isEqualTo(app.fieldtick.groupui.port.GroupActionResult.Failed)
    }
}

/** A core that has nothing; tests override what they need. */
private abstract class SimpleCore : app.fieldtick.group.GroupRepository {
    override val groups = kotlinx.coroutines.flow.MutableStateFlow<List<app.fieldtick.group.GroupSummary>>(emptyList())
    override val presence = kotlinx.coroutines.flow.MutableStateFlow<Map<app.fieldtick.group.MemberId, app.fieldtick.group.Presence>>(emptyMap())
    override val syncStatus = kotlinx.coroutines.flow.MutableStateFlow(app.fieldtick.group.SyncStatus())
    override fun outing(id: app.fieldtick.group.OutingId): kotlinx.coroutines.flow.Flow<app.fieldtick.group.OutingSnapshot> = kotlinx.coroutines.flow.emptyFlow()
    override fun beginInvite(group: app.fieldtick.group.GroupId): app.fieldtick.group.InviteSession = error("no")
    override suspend fun joinFromQr(payload: String): app.fieldtick.group.JoinSession = error("no")
    override suspend fun startOuting(group: app.fieldtick.group.GroupId, name: String): app.fieldtick.group.Outing = error("no")
    override suspend fun joinOuting(id: app.fieldtick.group.OutingId, mySessionUuid: String?) {}
    override suspend fun leaveOuting(id: app.fieldtick.group.OutingId) {}
    override suspend fun setSharing(sharing: app.fieldtick.group.SharingState) {}
    override suspend fun removeMember(group: app.fieldtick.group.GroupId, member: app.fieldtick.group.MemberId) {}
    override suspend fun leaveGroup(group: app.fieldtick.group.GroupId) {}
    override suspend fun dissolve(group: app.fieldtick.group.GroupId) {}
    override suspend fun keepFind(id: app.fieldtick.group.GroupFindId): Long = 0
}
