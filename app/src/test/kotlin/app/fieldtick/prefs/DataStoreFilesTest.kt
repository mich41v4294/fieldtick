package app.fieldtick.prefs

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.backup.BackupPrefsStore
import app.fieldtick.data.settings.SettingsRepository
import app.fieldtick.data.storage.PrefsDataStores
import app.fieldtick.integrations.IntegrationPrefsStore
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/**
 * The DataStore files are users' data: their names (and so the path `datastore/<name>.preferences_pb`) must never change,
 * or an update would silently reset the settings. A shared helper opens all of them, so pin the names here.
 */
@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [35])
class DataStoreFilesTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test fun `file names are unchanged`() {
        assertThat(UiPrefsStore.FILE_NAME).isEqualTo("fieldtick_ui")
        assertThat(BackupPrefsStore.FILE_NAME).isEqualTo("fieldtick_backup")
        assertThat(IntegrationPrefsStore.FILE_NAME).isEqualTo("fieldtick_integrations")
        assertThat(SettingsRepository.FILE_NAME).isEqualTo("fieldtick_settings")
    }

    @Test fun `the helper writes to datastore slash name preferences_pb`() = runBlocking {
        val job = Job()
        val ds = PrefsDataStores.create(context, CoroutineScope(Dispatchers.IO + job), "wp11_probe")
        ds.edit { it[booleanPreferencesKey("k")] = true }
        job.cancel()
        val file = File(context.applicationContext.filesDir, "datastore/wp11_probe.preferences_pb")
        assertThat(file.isFile).isTrue()
    }
}
