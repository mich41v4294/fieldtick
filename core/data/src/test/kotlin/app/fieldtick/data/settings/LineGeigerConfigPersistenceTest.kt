package app.fieldtick.data.settings

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.data.settings.SettingsDetectorConfigStore
import app.fieldtick.data.settings.SettingsRepository
import app.fieldtick.detector.CustomDetectorConfig
import app.fieldtick.detector.linegeiger.GeigerTube
import app.fieldtick.detector.linegeiger.LineGeigerConfig
import app.fieldtick.detector.linegeiger.LineGeigerConfigRepository
import app.fieldtick.detector.linegeiger.LineGeigerPreset
import app.fieldtick.detector.linegeiger.SavedLineGeigerConfig
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class LineGeigerConfigPersistenceTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun customRegexPersistsThroughBackupSnapshotAndSingleFileShare() = runTest {
        val repo1 = SettingsRepository(SettingsRepository.createDataStore(context, backgroundScope, "lg_cfg_1"))
        val store1 = SettingsDetectorConfigStore(repo1)
        val lgRepo1 = LineGeigerConfigRepository(store1)

        val saved = SavedLineGeigerConfig(
            id = "custom-esp32",
            displayName = "ESP32 CurieBT",
            config = LineGeigerConfig(
                preset = LineGeigerPreset.CUSTOM,
                customRegex = """CPS=(?<cps>\d+(?:\.\d+)?)\s+RATE=(?<usvh>\d+(?:\.\d+)?)\s+V=(?<vbat>\d+(?:\.\d+)?)""",
                tube = GeigerTube.SBM_19,
                baudRate = 115_200,
                nominalIntervalMs = 1_000L,
                initCommand = "START\\r\\n",
                pollCommand = "GET\\n",
                pollIntervalMs = 1_000L,
            ),
            createdAt = 123_456L,
        )
        lgRepo1.save(saved)
        assertThat(lgRepo1.list()).containsExactly(saved)

        // Single-file share envelope export & import
        val sharedJson = lgRepo1.exportJson(saved.id)!!
        assertThat(sharedJson).contains(CustomDetectorConfig.SCHEMA)
        val imported = lgRepo1.importJson(sharedJson, id = "shared-copy")
        assertThat(imported.displayName).isEqualTo("ESP32 CurieBT")
        assertThat(imported.config).isEqualTo(saved.config)

        // Full backup snapshot round-trip into a brand-new DataStore
        val snapshot = repo1.exportSnapshot()
        val repo2 = SettingsRepository(SettingsRepository.createDataStore(context, backgroundScope, "lg_cfg_2"))
        repo2.importSnapshot(snapshot)
        val lgRepo2 = LineGeigerConfigRepository(SettingsDetectorConfigStore(repo2))
        assertThat(lgRepo2.list()).containsExactly(saved, imported)

        lgRepo2.delete("custom-esp32")
        assertThat(lgRepo2.get("custom-esp32")).isNull()
        assertThat(lgRepo2.list()).containsExactly(imported)
    }
}
