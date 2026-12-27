package app.fieldtick.data.settings

import androidx.datastore.preferences.core.emptyPreferences
import app.fieldtick.model.AppSettings
import app.fieldtick.model.SettingStore
import app.fieldtick.model.SettingsRegistry
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The settings registry (docs/SETTINGS.md source) must describe exactly what the app stores, with the real defaults. */
class SettingsRegistryTest {
    private val appEntries get() = SettingsRegistry.all.filter { it.store == SettingStore.APP_SETTINGS }

    @Test fun `keys are unique`() {
        assertThat(SettingsRegistry.all.map { it.store to it.key }).containsNoDuplicates()
    }

    @Test fun `every registry default equals the live AppSettings default`() {
        val live = AppSettings()
        appEntries.forEach { d ->
            assertThat(d.read!!(live)).isEqualTo(d.default)
        }
    }

    @Test fun `registry keys and default values equal what SettingsCodec persists`() {
        val prefs = emptyPreferences().toMutablePreferences()
        SettingsCodec.writeSettings(prefs, AppSettings())
        val written = prefs.asMap().mapKeys { it.key.name }
        // Settings stored elsewhere (device.*) are not AppSettings fields.
        val persisted = written.filterKeys { !it.startsWith("device.") }
        // A null default (system default language) is simply not stored.
        val withDefault = appEntries.filter { it.default != null }
        assertThat(withDefault.map { it.key }.toSet()).isEqualTo(persisted.keys)
        withDefault.forEach { d -> assertThat(persisted.getValue(d.key)).isEqualTo(d.storedDefault) }
    }
}
