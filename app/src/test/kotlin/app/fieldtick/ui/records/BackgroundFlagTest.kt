package app.fieldtick.ui.records

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.data.db.FieldTickDatabase
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The real SQL behind "set as background" (the ViewModel tests use a fake store). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class BackgroundFlagTest {
    private val db = FieldTickDatabase.inMemory(ApplicationProvider.getApplicationContext())

    @After fun tearDown() = db.close()

    private suspend fun flags(): Map<Long, Boolean> = db.spectrumDao().observeSummaries().first().associate { it.id to it.isBackground }

    @Test fun onlyOneBackgroundPerDetectorAndFlowsRefresh() = runBlocking {
        val dao = db.spectrumDao()
        val a = dao.insert(snapshot(name = "old bg", isBackground = true, endWallMs = T0))
        val b = dao.insert(snapshot(name = "newer bg", isBackground = true, endWallMs = T0 + 10_000))
        val c = dao.insert(snapshot(name = "rock", endWallMs = T0 + 20_000))
        val other = dao.insert(snapshot(name = "friend bg", serial = "RC-103-000555", isBackground = true, endWallMs = T0 + 5_000))
        val before = dao.get(c)!!.counts

        // Already the newest background: the older flagged one must still be cleared.
        assertThat(setBackgroundFlag(db, b)).isTrue()
        assertThat(flags()).containsExactly(a, false, b, true, c, false, other, true)

        assertThat(setBackgroundFlag(db, c)).isTrue()
        assertThat(flags()).containsExactly(a, false, b, false, c, true, other, true)
        assertThat(dao.latestBackground("RC-110-000123")!!.id).isEqualTo(c)
        assertThat(dao.get(c)!!.counts).isEqualTo(before)

        // A live observer sees the raw UPDATE (Room invalidation).
        val observed = async(Dispatchers.IO) {
            withTimeout(5_000) { dao.observeSummaries().first { l -> l.single { it.id == a }.isBackground } }
        }
        delay(300)
        assertThat(setBackgroundFlag(db, a)).isTrue()
        assertThat(observed.await().single { it.id == c }.isBackground).isFalse()
        assertThat(setBackgroundFlag(db, 9_999)).isFalse()
    }
}
