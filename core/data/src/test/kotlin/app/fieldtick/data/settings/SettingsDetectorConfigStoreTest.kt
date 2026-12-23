package app.fieldtick.data.settings

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.detector.CustomDetectorConfig
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class SettingsDetectorConfigStoreTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun crudAndBackupSnapshotRoundTrip() = runTest {
        val repo1 = SettingsRepository(SettingsRepository.createDataStore(context, backgroundScope, "cfg_test_1"))
        val store1 = SettingsDetectorConfigStore(repo1)

        val serialCfg = CustomDetectorConfig(
            id = "esp-1",
            driverId = "line-geiger",
            displayName = "MightyOhm",
            configJson = """{"preset":"mightyohm","baud":9600}""",
            createdAt = 1_000L,
        )
        val audioCfg = CustomDetectorConfig(
            id = "aud-1",
            driverId = "audio-click",
            displayName = "USB Mic Counter",
            configJson = """{"sampleRateHz":48000,"threshold":0.25}""",
            createdAt = 2_000L,
        )

        store1.save(serialCfg)
        store1.save(audioCfg)
        assertThat(store1.get("esp-1")).isEqualTo(serialCfg)
        assertThat(store1.list()).containsExactly(serialCfg, audioCfg).inOrder()
        assertThat(store1.observeAll().first()).containsExactly(serialCfg, audioCfg).inOrder()

        // Export via the exact backup snapshot path and restore into a brand-new DataStore.
        val snapshot = repo1.exportSnapshot()
        assertThat(snapshot).contains("fieldtick.detector-config")

        val repo2 = SettingsRepository(SettingsRepository.createDataStore(context, backgroundScope, "cfg_test_2"))
        repo2.importSnapshot(snapshot)
        val store2 = SettingsDetectorConfigStore(repo2)
        assertThat(store2.list()).containsExactly(serialCfg, audioCfg).inOrder()

        store2.delete("esp-1")
        assertThat(store2.get("esp-1")).isNull()
        assertThat(store2.list()).containsExactly(audioCfg)
    }
}
