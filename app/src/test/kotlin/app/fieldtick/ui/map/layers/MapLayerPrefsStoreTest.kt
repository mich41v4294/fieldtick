package app.fieldtick.ui.map.layers

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import app.fieldtick.prefs.UiPrefsStore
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

/** The own-data switches used to reset after process death; they are stored now, and an older prefs file still reads. */
class MapLayerPrefsStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun `switches pins and opacity survive a new store on the same file (process death)`() = runTest {
        val file = File(tmp.root, "ui.preferences_pb")
        // "Process death": the first DataStore is closed (its scope cancelled) before the file is opened again; two live
        // DataStores on one file are not allowed and UiPrefsStore.prefs would swallow that error as "defaults".
        val firstScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val first = UiPrefsStore(PreferenceDataStoreFactory.create(scope = firstScope) { file })
        first.update { it.withMapLayerPrefs(it.mapLayerPrefs().copy(track = false, finds = false, lidar = true, lidarOpacity = 0.3f, pinned = listOf(app.fieldtick.map.layers.LayerId.COVERAGE))) }
        firstScope.coroutineContext[Job]!!.cancelAndJoin()

        val reopened = UiPrefsStore(PreferenceDataStoreFactory.create(scope = backgroundScope) { file })
        val p = reopened.prefs.first().mapLayerPrefs()
        assertThat(p.track).isFalse()
        assertThat(p.finds).isFalse()
        assertThat(p.heat).isTrue()
        assertThat(p.lidar).isTrue()
        assertThat(p.lidarOpacity).isEqualTo(0.3f)
        assertThat(p.pinned).containsExactly(app.fieldtick.map.layers.LayerId.COVERAGE)
    }

    @Test fun `an older prefs file without the map keys keeps every other setting and gets today's defaults`() = runTest {
        val ds = PreferenceDataStoreFactory.create(scope = backgroundScope) { File(tmp.root, "old.preferences_pb") }
        ds.edit {
            it[booleanPreferencesKey("coverageEnabled")] = true
            it[stringPreferencesKey("heatHistoryStat")] = "MEAN"
        }
        val prefs = UiPrefsStore(ds).prefs.first()
        assertThat(prefs.coverageEnabled).isTrue()
        assertThat(prefs.heatHistoryStat).isEqualTo("MEAN")
        val map = prefs.mapLayerPrefs()
        assertThat(map.track && map.heat && map.finds && map.custom).isTrue()
        assertThat(map.pinned).isEqualTo(QuickChips.DEFAULT)
        // Writing the map choices does not disturb the old ones.
        UiPrefsStore(ds).update { it.withMapLayerPrefs(map.copy(track = false)) }
        val after = UiPrefsStore(ds).prefs.first()
        assertThat(after.coverageEnabled).isTrue()
        assertThat(after.heatHistoryStat).isEqualTo("MEAN")
        assertThat(after.mapShowTrack).isFalse()
    }
}
