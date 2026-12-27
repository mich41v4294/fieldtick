package app.fieldtick.prefs

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The tilted 3D view's switch and relief strength: off by default, stored across a restart. */
class Terrain3dPrefsTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun `off by default with 1_5x strength`() = runTest {
        val store = UiPrefsStore(PreferenceDataStoreFactory.create(scope = backgroundScope) { File(tmp.root, "d.preferences_pb") })
        val p = store.prefs.first()
        assertThat(p.map3dEnabled).isFalse()
        assertThat(p.map3dExaggeration).isEqualTo(1.5f)
    }

    @Test fun `switch and strength persist across a new store on the same file`() = runTest {
        val file = File(tmp.root, "p.preferences_pb")
        // The first DataStore is closed before the file is opened again (two live DataStores on one file are not allowed).
        val firstScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        UiPrefsStore(PreferenceDataStoreFactory.create(scope = firstScope) { file }).update { it.copy(map3dEnabled = true, map3dExaggeration = 2.5f) }
        firstScope.coroutineContext[Job]!!.cancelAndJoin()
        val p = UiPrefsStore(PreferenceDataStoreFactory.create(scope = backgroundScope) { file }).prefs.first()
        assertThat(p.map3dEnabled).isTrue()
        assertThat(p.map3dExaggeration).isEqualTo(2.5f)
    }
}
