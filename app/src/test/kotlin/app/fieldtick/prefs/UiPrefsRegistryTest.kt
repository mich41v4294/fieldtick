package app.fieldtick.prefs

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import app.fieldtick.model.SettingStore
import app.fieldtick.model.SettingsRegistry
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** [UiPrefs] declares its defaults from [SettingsRegistry] (docs/SETTINGS.md source); keys and values must match what is stored. */
class UiPrefsRegistryTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun `registry keys and defaults equal what UiPrefsStore persists`() = runTest {
        val ds = PreferenceDataStoreFactory.create(scope = backgroundScope) { File(tmp.root, "ui.preferences_pb") }
        UiPrefsStore(ds).update { it }
        val stored = ds.data.first().asMap().mapKeys { it.key.name }
        val ui = SettingsRegistry.all.filter { it.store == SettingStore.UI_PREFS }
        // Nullable entries (ttsEngine, chartRange) are not written while null.
        assertThat(ui.filter { it.default != null }.map { it.key }.toSet()).isEqualTo(stored.keys)
        ui.filter { it.default != null }.forEach { assertThat(stored[it.key]).isEqualTo(it.storedDefault) }
    }

    @Test fun `raw capture is off unless the user opts in`() {
        assertThat(UiPrefs().rawCapture).isFalse()
        assertThat(SettingsRegistry.all.single { it.key == "rawCapture" }.default).isEqualTo(false)
    }
}
